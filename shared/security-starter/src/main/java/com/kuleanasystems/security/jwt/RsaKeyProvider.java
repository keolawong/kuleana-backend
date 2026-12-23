package com.kuleanasystems.security.jwt;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.math.BigInteger;
import java.nio.charset.StandardCharsets;
import java.security.KeyFactory;
import java.security.KeyPair;
import java.security.KeyPairGenerator;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.security.interfaces.RSAPrivateKey;
import java.security.interfaces.RSAPublicKey;
import java.security.spec.PKCS8EncodedKeySpec;
import java.security.spec.X509EncodedKeySpec;
import java.util.Base64;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * Provides the RSA 2048-bit keypair (or public key) used for RS256 JWT signing and JWKS publication.
 *
 * <p>When PEM strings are supplied via configuration/environment variables, loads those keys.
 * Otherwise generates an ephemeral 2048-bit RSA keypair with a deterministic fingerprint-based
 * {@code kid} suitable for local development and tests.</p>
 */
public class RsaKeyProvider {

    private static final Logger log = LoggerFactory.getLogger(RsaKeyProvider.class);

    private final String keyId;
    private final RSAPublicKey publicKey;
    private final RSAPrivateKey privateKey;

    /**
     * Generates an ephemeral 2048-bit RSA keypair for local/test usage.
     */
    public RsaKeyProvider() {
        this((String) null, (String) null, null);
    }

    /**
     * Creates an {@link RsaKeyProvider} from optional PEM-encoded private/public keys and key ID.
     *
     * @param privateKeyPem PKCS#8 PEM private key (optional if only verifying or generating ephemeral pair)
     * @param publicKeyPem  X.509 PEM public key (optional if generating ephemeral pair)
     * @param configuredKid explicit key ID; if blank, derived deterministically from the public key
     */
    public RsaKeyProvider(String privateKeyPem, String publicKeyPem, String configuredKid) {
        this(privateKeyPem, publicKeyPem, configuredKid, true);
    }

    /**
     * Creates an {@link RsaKeyProvider} from optional PEM-encoded private/public keys and key ID.
     *
     * @param privateKeyPem  PKCS#8 PEM private key (optional if only verifying or generating ephemeral pair)
     * @param publicKeyPem   X.509 PEM public key (optional if generating ephemeral pair)
     * @param configuredKid  explicit key ID; if blank, derived deterministically from the public key
     * @param allowEphemeral if {@code false}, fails startup when no PEM key material is configured
     */
    public RsaKeyProvider(String privateKeyPem, String publicKeyPem, String configuredKid, boolean allowEphemeral) {
        boolean hasPrivate = privateKeyPem != null && !privateKeyPem.isBlank();
        boolean hasPublic = publicKeyPem != null && !publicKeyPem.isBlank();

        if (hasPrivate && hasPublic) {
            this.privateKey = parsePrivateKey(privateKeyPem);
            this.publicKey = parsePublicKey(publicKeyPem);
            log.info("Loaded RSA signing keypair from configured PEM material");
        } else if (hasPrivate) {
            throw new IllegalStateException(
                    "Both security.jwt.private-key-pem and security.jwt.public-key-pem must be configured together");
        } else if (hasPublic) {
            this.privateKey = null;
            this.publicKey = parsePublicKey(publicKeyPem);
            log.info("Loaded RSA verification public key from configured PEM material");
        } else {
            if (!allowEphemeral) {
                throw new IllegalStateException(
                        "RSA PEM keys must be configured outside local/dev/test profiles "
                                + "(set security.jwt.private-key-pem and security.jwt.public-key-pem).");
            }
            KeyPair kp = generateEphemeralKeyPair();
            this.privateKey = (RSAPrivateKey) kp.getPrivate();
            this.publicKey = (RSAPublicKey) kp.getPublic();
            log.warn("No RSA PEM keys configured; generated ephemeral 2048-bit RSA keypair for local/test use");
        }

        this.keyId = (configuredKid != null && !configuredKid.isBlank())
                ? configuredKid.trim()
                : computeKeyId(this.publicKey);
    }

    /**
     * Creates an {@link RsaKeyProvider} directly from existing key objects.
     */
    public RsaKeyProvider(RSAPrivateKey privateKey, RSAPublicKey publicKey, String keyId) {
        if (publicKey == null) {
            throw new IllegalArgumentException("publicKey must not be null");
        }
        this.privateKey = privateKey;
        this.publicKey = publicKey;
        this.keyId = (keyId != null && !keyId.isBlank()) ? keyId.trim() : computeKeyId(publicKey);
    }

    public String getKeyId() {
        return keyId;
    }

    public RSAPublicKey getPublicKey() {
        return publicKey;
    }

    public RSAPrivateKey getPrivateKey() {
        if (privateKey == null) {
            throw new IllegalStateException("RSA private key is not configured on this RsaKeyProvider (verification-only mode)");
        }
        return privateKey;
    }

    public boolean canSign() {
        return privateKey != null;
    }

    /**
     * Returns an RFC 7517 compliant JWK Set map ready to be served at {@code /.well-known/jwks.json}.
     */
    public Map<String, Object> getJwkSet() {
        Map<String, Object> jwk = new LinkedHashMap<>();
        jwk.put("kty", "RSA");
        jwk.put("use", "sig");
        jwk.put("alg", "RS256");
        jwk.put("kid", keyId);
        jwk.put("n", toBase64UrlUnsigned(publicKey.getModulus()));
        jwk.put("e", toBase64UrlUnsigned(publicKey.getPublicExponent()));

        Map<String, Object> jwkSet = new LinkedHashMap<>();
        jwkSet.put("keys", List.of(jwk));
        return jwkSet;
    }

    private static KeyPair generateEphemeralKeyPair() {
        try {
            KeyPairGenerator generator = KeyPairGenerator.getInstance("RSA");
            generator.initialize(2048);
            return generator.generateKeyPair();
        } catch (NoSuchAlgorithmException e) {
            throw new IllegalStateException("RSA algorithm unavailable in JVM", e);
        }
    }

    private static RSAPrivateKey parsePrivateKey(String pem) {
        try {
            String normalized = stripPemHeaders(pem, "PRIVATE KEY");
            byte[] decoded = Base64.getMimeDecoder().decode(normalized);
            PKCS8EncodedKeySpec spec = new PKCS8EncodedKeySpec(decoded);
            return (RSAPrivateKey) KeyFactory.getInstance("RSA").generatePrivate(spec);
        } catch (Exception e) {
            throw new IllegalStateException("Failed to parse RSA PKCS#8 private key PEM", e);
        }
    }

    private static RSAPublicKey parsePublicKey(String pem) {
        try {
            String normalized = stripPemHeaders(pem, "PUBLIC KEY");
            byte[] decoded = Base64.getMimeDecoder().decode(normalized);
            X509EncodedKeySpec spec = new X509EncodedKeySpec(decoded);
            return (RSAPublicKey) KeyFactory.getInstance("RSA").generatePublic(spec);
        } catch (Exception e) {
            throw new IllegalStateException("Failed to parse RSA X.509 public key PEM", e);
        }
    }

    private static String stripPemHeaders(String pem, String label) {
        return pem
                .replace("\\n", "\n")
                .replace("-----BEGIN " + label + "-----", "")
                .replace("-----END " + label + "-----", "")
                .replaceAll("\\s+", "");
    }

    private static String computeKeyId(RSAPublicKey key) {
        try {
            MessageDigest sha256 = MessageDigest.getInstance("SHA-256");
            byte[] hash = sha256.digest(key.getEncoded());
            return "kule-" + Base64.getUrlEncoder().withoutPadding().encodeToString(hash).substring(0, 16);
        } catch (NoSuchAlgorithmException e) {
            return "kule-" + Integer.toHexString(
                    new String(key.getEncoded(), StandardCharsets.ISO_8859_1).hashCode());
        }
    }

    private static String toBase64UrlUnsigned(BigInteger value) {
        byte[] bytes = value.toByteArray();
        if (bytes.length > 1 && bytes[0] == 0) {
            byte[] trimmed = new byte[bytes.length - 1];
            System.arraycopy(bytes, 1, trimmed, 0, trimmed.length);
            bytes = trimmed;
        }
        return Base64.getUrlEncoder().withoutPadding().encodeToString(bytes);
    }
}
