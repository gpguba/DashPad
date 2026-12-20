package com.gerf.dashpad.tesla;

/** The phone's P-256 key. The car knows it by its public half once it has been added as a key. */
public interface EcdhKey {
    /** 65-byte uncompressed public key (0x04 || X || Y). */
    byte[] publicBytes();

    /** ECDH with the car's public key: the 32-byte X coordinate of the shared point. */
    byte[] sharedX(byte[] peerPublic) throws Exception;

    /** Where the private key lives, for the settings screen. */
    String where();
}
