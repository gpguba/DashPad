// fakecar emulates a Tesla's BLE command endpoint over TCP using vehicle-command's own
// vehicle-side Verifier, so a client implementation can be tested end to end.
// Framing is the BLE framing: 2-byte big-endian length + RoutableMessage.
package main

import (
	"bufio"
	"crypto/rand"
	"encoding/binary"
	"errors"
	"flag"
	"fmt"
	"io"
	"net"
	"os"
	"sync"
	"time"

	"google.golang.org/protobuf/encoding/prototext"
	"google.golang.org/protobuf/proto"

	"github.com/teslamotors/vehicle-command/internal/authentication"
	"github.com/teslamotors/vehicle-command/pkg/protocol/protobuf/carserver"
	"github.com/teslamotors/vehicle-command/pkg/protocol/protobuf/signatures"
	universal "github.com/teslamotors/vehicle-command/pkg/protocol/protobuf/universalmessage"
	"github.com/teslamotors/vehicle-command/pkg/protocol/protobuf/vcsec"
)

var vin = flag.String("vin", "5YJ3E1EA7KF000001", "VIN")
var addr = flag.String("addr", "127.0.0.1:9911", "listen address")
var rotateAt = flag.Int("rotate-at", 3, "rotate the infotainment epoch before this infotainment command (0=never)")

type car struct {
	keys      map[universal.Domain]authentication.ECDHPrivateKey
	verifiers map[universal.Domain]*authentication.Verifier
	whitelist map[string]bool
	respCtr   uint32
	infoCmds  int
	portOpen  bool
	locked    bool
	trunkOpen bool
	frunkOpen bool
	sentry    bool
	slowFlash bool
	songStart time.Time
	w         io.Writer
	wmu       sync.Mutex
}

func main() {
	flag.Parse()
	ln, err := net.Listen("tcp", *addr)
	if err != nil {
		panic(err)
	}
	fmt.Println("fakecar listening on", *addr, "vin", *vin)
	c := &car{
		keys:      map[universal.Domain]authentication.ECDHPrivateKey{},
		verifiers: map[universal.Domain]*authentication.Verifier{},
		whitelist: map[string]bool{},
	}
	for _, d := range []universal.Domain{universal.Domain_DOMAIN_VEHICLE_SECURITY, universal.Domain_DOMAIN_INFOTAINMENT} {
		k, _ := authentication.NewECDHPrivateKey(rand.Reader)
		c.keys[d] = k
	}
	for {
		conn, err := ln.Accept()
		if err != nil {
			panic(err)
		}
		fmt.Println("client connected")
		c.w = conn
		c.serve(bufio.NewReader(conn))
		fmt.Println("client gone")
	}
}

func (c *car) serve(r *bufio.Reader) {
	for {
		var hdr [2]byte
		if _, err := io.ReadFull(r, hdr[:]); err != nil {
			return
		}
		n := binary.BigEndian.Uint16(hdr[:])
		buf := make([]byte, n)
		if _, err := io.ReadFull(r, buf); err != nil {
			return
		}
		c.handle(buf)
	}
}

func (c *car) send(m proto.Message) {
	b, err := proto.Marshal(m)
	if err != nil {
		panic(err)
	}
	out := make([]byte, 2+len(b))
	binary.BigEndian.PutUint16(out, uint16(len(b)))
	copy(out[2:], b)
	c.wmu.Lock()
	c.w.Write(out)
	c.wmu.Unlock()
}

func (c *car) handle(buf []byte) {
	var m universal.RoutableMessage
	if err := proto.Unmarshal(buf, &m); err != nil || m.GetToDestination() == nil {
		// Bare ToVCSECMessage (add-key request)
		var tv vcsec.ToVCSECMessage
		if err := proto.Unmarshal(buf, &tv); err != nil {
			fmt.Println("RX garbage")
			return
		}
		var u vcsec.UnsignedMessage
		if err := proto.Unmarshal(tv.GetSignedMessage().GetProtobufMessageAsBytes(), &u); err != nil {
			fmt.Println("RX bad add-key inner")
			return
		}
		fmt.Printf("RX ADD-KEY sigType=%v %s\n", tv.GetSignedMessage().GetSignatureType(), prototext.Format(&u))
		pk := u.GetWhitelistOperation().GetAddKeyToWhitelistAndAddPermissions().GetKey().GetPublicKeyRaw()
		info := vcsec.WhitelistOperationInformation_E_WHITELISTOPERATION_INFORMATION_NONE
		if c.whitelist[string(pk)] {
			info = vcsec.WhitelistOperationInformation_E_WHITELISTOPERATION_INFORMATION_ATTEMPTING_TO_ADD_KEY_THAT_IS_ALREADY_ON_THE_WHITELIST
		} else if len(pk) == 65 {
			c.whitelist[string(pk)] = true
			fmt.Println("  (simulated card tap + Confirm: key added)")
		}
		// Real cars answer with a RoutableMessage addressed to a domain, not to the client.
		wrap := func(m *vcsec.FromVCSECMessage) *universal.RoutableMessage {
			b, _ := proto.Marshal(m)
			return &universal.RoutableMessage{
				ToDestination:   &universal.Destination{SubDestination: &universal.Destination_Domain{Domain: universal.Domain_DOMAIN_BROADCAST}},
				FromDestination: &universal.Destination{SubDestination: &universal.Destination_Domain{Domain: universal.Domain_DOMAIN_VEHICLE_SECURITY}},
				Payload:         &universal.RoutableMessage_ProtobufMessageAsBytes{ProtobufMessageAsBytes: b},
			}
		}
		c.send(wrap(&vcsec.FromVCSECMessage{SubMessage: &vcsec.FromVCSECMessage_CommandStatus{CommandStatus: &vcsec.CommandStatus{
			OperationStatus: vcsec.OperationStatus_E_OPERATIONSTATUS_WAIT}}}))
		c.send(wrap(&vcsec.FromVCSECMessage{SubMessage: &vcsec.FromVCSECMessage_CommandStatus{CommandStatus: &vcsec.CommandStatus{
			OperationStatus: vcsec.OperationStatus_E_OPERATIONSTATUS_OK,
			SubMessage: &vcsec.CommandStatus_WhitelistOperationStatus{WhitelistOperationStatus: &vcsec.WhitelistOperationStatus{
				WhitelistOperationInformation: info,
			}},
		}}}))
		// And a bare vehicle status, as seen from a real car.
		c.send(&vcsec.FromVCSECMessage{SubMessage: &vcsec.FromVCSECMessage_VehicleStatus{VehicleStatus: &vcsec.VehicleStatus{
			VehicleLockState: vcsec.VehicleLockState_E_VEHICLELOCKSTATE_LOCKED}}})
		return
	}

	domain := m.GetToDestination().GetDomain()
	reply := &universal.RoutableMessage{
		ToDestination:   &universal.Destination{SubDestination: &universal.Destination_RoutingAddress{RoutingAddress: m.GetFromDestination().GetRoutingAddress()}},
		FromDestination: &universal.Destination{SubDestination: &universal.Destination_Domain{Domain: domain}},
		RequestUuid:     m.GetUuid(),
	}

	if req := m.GetSessionInfoRequest(); req != nil {
		fmt.Printf("RX session info request for %v\n", domain)
		if !c.whitelist[string(req.GetPublicKey())] {
			if domain == universal.Domain_DOMAIN_VEHICLE_SECURITY {
				fmt.Println("  key not on whitelist -> untagged session info, KEY_NOT_ON_WHITELIST")
				b, _ := proto.Marshal(&signatures.SessionInfo{Status: signatures.Session_Info_Status_SESSION_INFO_STATUS_KEY_NOT_ON_WHITELIST})
				reply.Payload = &universal.RoutableMessage_SessionInfo{SessionInfo: b}
			} else {
				fmt.Println("  key not on whitelist -> UNKNOWN_KEY_ID")
				reply.SignedMessageStatus = &universal.MessageStatus{
					OperationStatus:    universal.OperationStatus_E_OPERATIONSTATUS_ERROR,
					SignedMessageFault: universal.MessageFault_E_MESSAGEFAULT_ERROR_UNKNOWN_KEY_ID,
				}
			}
			c.send(reply)
			return
		}
		v, err := authentication.NewVerifier(c.keys[domain], []byte(*vin), domain, req.GetPublicKey())
		if err != nil {
			panic(err)
		}
		c.verifiers[domain] = v
		if err := v.SetSessionInfo(m.GetUuid(), reply); err != nil {
			panic(err)
		}
		c.send(reply)
		return
	}

	if m.GetSignatureData() == nil && domain == universal.Domain_DOMAIN_VEHICLE_SECURITY {
		// Unsigned VCSEC query, as vehicle-command sends for body-controller-state.
		var u vcsec.UnsignedMessage
		if err := proto.Unmarshal(m.GetProtobufMessageAsBytes(), &u); err != nil || u.GetInformationRequest() == nil {
			fmt.Println("RX unsigned VCSEC that isn't an information request")
			return
		}
		fmt.Printf("RX unsigned VCSEC info request: %s\n", prototext.Format(&u))
		port := vcsec.ClosureState_E_CLOSURESTATE_CLOSED
		if c.portOpen {
			port = vcsec.ClosureState_E_CLOSURESTATE_OPEN
		}
		cl := func(open bool) vcsec.ClosureState_E {
			if open {
				return vcsec.ClosureState_E_CLOSURESTATE_OPEN
			}
			return vcsec.ClosureState_E_CLOSURESTATE_CLOSED
		}
		lock := vcsec.VehicleLockState_E_VEHICLELOCKSTATE_UNLOCKED
		if c.locked {
			lock = vcsec.VehicleLockState_E_VEHICLELOCKSTATE_LOCKED
		}
		b, _ := proto.Marshal(&vcsec.FromVCSECMessage{SubMessage: &vcsec.FromVCSECMessage_VehicleStatus{VehicleStatus: &vcsec.VehicleStatus{
			ClosureStatuses:    &vcsec.ClosureStatuses{ChargePort: port, RearTrunk: cl(c.trunkOpen), FrontTrunk: cl(c.frunkOpen)},
			VehicleLockState:   lock,
			// Real cars have been seen reporting sleep status as UNKNOWN (0) while awake.
			VehicleSleepStatus: vcsec.VehicleSleepStatus_E_VEHICLE_SLEEP_STATUS_UNKNOWN,
		}}})
		reply.Payload = &universal.RoutableMessage_ProtobufMessageAsBytes{ProtobufMessageAsBytes: b}
		c.send(reply)
		return
	}

	v := c.verifiers[domain]
	if v == nil {
		fmt.Println("RX command with no session")
		return
	}
	if domain == universal.Domain_DOMAIN_INFOTAINMENT {
		c.infoCmds++
		if *rotateAt > 0 && c.infoCmds == *rotateAt {
			fmt.Println("  (simulating infotainment reboot: new epoch)")
			nv, _ := authentication.NewVerifier(c.keys[domain], []byte(*vin), domain, m.GetSignatureData().GetSignerIdentity().GetPublicKey())
			c.verifiers[domain] = nv
			v = nv
		}
	}
	plaintext, err := v.Verify(&m)
	if err != nil {
		var sigErr *authentication.InvalidSignatureError
		if errors.As(err, &sigErr) {
			fmt.Printf("  verify fault %v -> sending session info\n", sigErr.Code)
			reply.SignedMessageStatus = &universal.MessageStatus{OperationStatus: universal.OperationStatus_E_OPERATIONSTATUS_ERROR, SignedMessageFault: sigErr.Code}
			reply.Payload = &universal.RoutableMessage_SessionInfo{SessionInfo: sigErr.EncodedInfo}
			reply.SubSigData = &universal.RoutableMessage_SignatureData{SignatureData: &signatures.SignatureData{
				SigType: &signatures.SignatureData_SessionInfoTag{SessionInfoTag: &signatures.HMAC_Signature_Data{Tag: sigErr.Tag}}}}
			c.send(reply)
			return
		}
		fmt.Println("  VERIFY FAILED:", err)
		reply.SignedMessageStatus = &universal.MessageStatus{OperationStatus: universal.OperationStatus_E_OPERATIONSTATUS_ERROR, SignedMessageFault: universal.MessageFault_E_MESSAGEFAULT_ERROR_INVALID_SIGNATURE}
		c.send(reply)
		return
	}
	reqID := authentication.RequestID(&m)
	var respPayload []byte
	switch domain {
	case universal.Domain_DOMAIN_INFOTAINMENT:
		var a carserver.Action
		if err := proto.Unmarshal(plaintext, &a); err != nil {
			fmt.Println("  BAD ACTION PROTOBUF:", err)
			return
		}
		fmt.Printf("RX OK infotainment flags=%d: %s\n", m.GetFlags(), prototext.Format(&a))
		resp := &carserver.Response{ActionStatus: &carserver.ActionStatus{Result: carserver.OperationStatus_E_OPERATIONSTATUS_OK}}
		if gvd := a.GetVehicleAction().GetGetVehicleData(); gvd != nil && gvd.GetGetMediaState() == nil {
			vd := &carserver.VehicleData{}
			if gvd.GetGetChargeState() != nil {
				vd.ChargeState = &carserver.ChargeState{
					ChargingState:        &carserver.ChargeState_ChargingState{Type: &carserver.ChargeState_ChargingState_Charging{Charging: &carserver.Void{}}},
					OptionalBatteryLevel: &carserver.ChargeState_BatteryLevel{BatteryLevel: 78},
					OptionalBatteryRange: &carserver.ChargeState_BatteryRange{BatteryRange: 256.3},
					OptionalChargePortDoorOpen: &carserver.ChargeState_ChargePortDoorOpen{ChargePortDoorOpen: true},
				}
			}
			if gvd.GetGetLocationState() != nil {
				vd.LocationState = &carserver.LocationState{
					OptionalLatitude:  &carserver.LocationState_Latitude{Latitude: -37.8136},
					OptionalLongitude: &carserver.LocationState_Longitude{Longitude: 144.9631},
				}
			}
			if gvd.GetGetClosuresState() != nil {
				st := &carserver.ClosuresState_SentryModeState{Type: &carserver.ClosuresState_SentryModeState_Off{Off: &carserver.Void{}}}
				if c.sentry {
					st = &carserver.ClosuresState_SentryModeState{Type: &carserver.ClosuresState_SentryModeState_Armed{Armed: &carserver.Void{}}}
				}
				vd.ClosuresState = &carserver.ClosuresState{SentryModeState: st}
			}
			resp.ResponseMsg = &carserver.Response_VehicleData{VehicleData: vd}
		} else if a.GetVehicleAction().GetGetVehicleData() != nil {
			if c.songStart.IsZero() {
				c.songStart = time.Now().Add(-83 * time.Second)
			}
			el := int32(time.Since(c.songStart) / time.Millisecond)
			resp.ResponseMsg = &carserver.Response_VehicleData{VehicleData: &carserver.VehicleData{
				MediaState: &carserver.MediaState{
					OptionalNowPlayingArtist:    &carserver.MediaState_NowPlayingArtist{NowPlayingArtist: "Test Artist"},
					OptionalNowPlayingTitle:     &carserver.MediaState_NowPlayingTitle{NowPlayingTitle: "Test Song"},
					OptionalAudioVolume:         &carserver.MediaState_AudioVolume{AudioVolume: 4.5},
					OptionalAudioVolumeMax:      &carserver.MediaState_AudioVolumeMax{AudioVolumeMax: 10.333333},
					OptionalNowPlayingSource:    &carserver.MediaState_NowPlayingSource{NowPlayingSource: carserver.MediaSourceType_MediaSourceType_Spotify},
					OptionalMediaPlaybackStatus: &carserver.MediaState_MediaPlaybackStatus{MediaPlaybackStatus: carserver.MediaPlaybackStatus_Playing},
				},
				MediaDetailState: &carserver.MediaDetailState{
					OptionalNowPlayingDuration: &carserver.MediaDetailState_NowPlayingDuration{NowPlayingDuration: 215000},
					OptionalNowPlayingElapsed:  &carserver.MediaDetailState_NowPlayingElapsed{NowPlayingElapsed: el},
					OptionalNowPlayingAlbum:    &carserver.MediaDetailState_NowPlayingAlbum{NowPlayingAlbum: "Test Album"},
				},
			}}
		}
		if sm := a.GetVehicleAction().GetVehicleControlSetSentryModeAction(); sm != nil {
			c.sentry = sm.GetOn()
		}
		if a.GetVehicleAction().GetChargePortDoorOpen() != nil {
			c.portOpen = true
		}
		if a.GetVehicleAction().GetChargePortDoorClose() != nil {
			c.portOpen = false
		}
		if a.GetVehicleAction().GetVehicleControlHonkHornAction() != nil {
			resp.ActionStatus = &carserver.ActionStatus{Result: carserver.OperationStatus_E_OPERATIONSTATUS_ERROR,
				ResultReason: &carserver.ResultReason{Reason: &carserver.ResultReason_PlainText{PlainText: "car is driving"}}}
		}
		respPayload, _ = proto.Marshal(resp)
		if a.GetVehicleAction().GetVehicleControlFlashLightsAction() != nil && !c.slowFlash {
			c.slowFlash = true // next flash will be late
		} else if a.GetVehicleAction().GetVehicleControlFlashLightsAction() != nil && c.slowFlash {
			fmt.Println("  (late: answering in 12 s)")
			rp, fl := respPayload, m.GetFlags()
			time.AfterFunc(12*time.Second, func() { c.sendEncrypted(v, reply, rp, reqID, fl) })
			return
		}
	case universal.Domain_DOMAIN_VEHICLE_SECURITY:
		var u vcsec.UnsignedMessage
		if err := proto.Unmarshal(plaintext, &u); err != nil {
			fmt.Println("  BAD VCSEC PROTOBUF:", err)
			return
		}
		fmt.Printf("RX OK vcsec flags=%d: %s (has RKE=%v)\n", m.GetFlags(), prototext.Format(&u), u.GetSubMessage() != nil)
		if _, ok := u.GetSubMessage().(*vcsec.UnsignedMessage_RKEAction); ok {
			switch u.GetRKEAction() {
			case vcsec.RKEAction_E_RKE_ACTION_LOCK:
				c.locked = true
			case vcsec.RKEAction_E_RKE_ACTION_UNLOCK:
				c.locked = false
			}
		}
		if cm := u.GetClosureMoveRequest(); cm != nil {
			switch cm.GetRearTrunk() {
			case vcsec.ClosureMoveType_E_CLOSURE_MOVE_TYPE_MOVE:
				c.trunkOpen = !c.trunkOpen
			case vcsec.ClosureMoveType_E_CLOSURE_MOVE_TYPE_OPEN:
				c.trunkOpen = true
			case vcsec.ClosureMoveType_E_CLOSURE_MOVE_TYPE_CLOSE:
				c.trunkOpen = false
			}
			if cm.GetFrontTrunk() == vcsec.ClosureMoveType_E_CLOSURE_MOVE_TYPE_MOVE {
				c.frunkOpen = true
			}
		}
		// Real cars send a status first, then the result.
		st, _ := proto.Marshal(&vcsec.FromVCSECMessage{SubMessage: &vcsec.FromVCSECMessage_CommandStatus{CommandStatus: &vcsec.CommandStatus{OperationStatus: vcsec.OperationStatus_E_OPERATIONSTATUS_OK}}})
		c.sendEncrypted(v, reply, st, reqID, m.GetFlags())
		respPayload, _ = proto.Marshal(&vcsec.FromVCSECMessage{})
		if cm := u.GetClosureMoveRequest(); cm != nil && cm.GetTonneau() == vcsec.ClosureMoveType_E_CLOSURE_MOVE_TYPE_MOVE {
			fmt.Println("  (slow: final result in 9 s)")
			rp, fl := respPayload, m.GetFlags()
			time.AfterFunc(9*time.Second, func() { c.sendEncrypted(v, reply, rp, reqID, fl) })
			return
		}
	}
	c.sendEncrypted(v, reply, respPayload, reqID, m.GetFlags())
}

func (c *car) sendEncrypted(v *authentication.Verifier, tmpl *universal.RoutableMessage, payload, reqID []byte, flags uint32) {
	r := proto.Clone(tmpl).(*universal.RoutableMessage)
	r.Flags = flags
	r.Payload = &universal.RoutableMessage_ProtobufMessageAsBytes{ProtobufMessageAsBytes: payload}
	if flags&(1<<universal.Flags_FLAG_ENCRYPT_RESPONSE) != 0 {
		c.respCtr++
		if err := v.Encrypt(r, reqID, c.respCtr); err != nil {
			fmt.Fprintln(os.Stderr, "encrypt:", err)
		}
	}
	c.send(r)
}
