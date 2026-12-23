package org.booklore.service.moonsync.store.drive;

import com.nimbusds.jose.JOSEException;
import com.nimbusds.jose.JWSAlgorithm;
import com.nimbusds.jose.JWSHeader;
import com.nimbusds.jose.crypto.RSASSASigner;
import com.nimbusds.jwt.JWTClaimsSet;
import com.nimbusds.jwt.SignedJWT;
import org.booklore.service.moonsync.store.MoonStoreException;
import org.booklore.service.moonsync.store.MoonStoreException.Problem;
import tools.jackson.core.JacksonException;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.InvalidPathException;
import java.nio.file.Path;
import java.security.GeneralSecurityException;
import java.security.KeyFactory;
import java.security.PrivateKey;
import java.security.spec.PKCS8EncodedKeySpec;
import java.time.Duration;
import java.time.Instant;
import java.util.Base64;
import java.util.Date;

/**
 * A Google service account's key file, as the Google Cloud console hands it out. Error messages never quote the file.
 *
 * @param email the account a Drive folder is shared with
 */
record ServiceAccountKey(String email, String keyId, PrivateKey privateKey) {

    private static final Duration LIFETIME = Duration.ofHours(1);

    static ServiceAccountKey read(String file, ObjectMapper objectMapper) {
        if (file == null || file.isBlank()) {
            throw new MoonStoreException(Problem.CREDENTIALS_NOT_SET, "No service-account file is set");
        }
        byte[] content;
        try {
            content = Files.readAllBytes(Path.of(file));
        } catch (IOException | InvalidPathException e) {
            throw new MoonStoreException(Problem.CREDENTIALS_NOT_FOUND, "Can't read the service-account file " + file, e);
        }
        try {
            JsonNode json = objectMapper.readTree(content);
            String email = json.path("client_email").asString("");
            String key = json.path("private_key").asString("");
            if (email.isBlank() || key.isBlank()) {
                throw new MoonStoreException(Problem.CREDENTIALS_INVALID, file + " has no client_email or private_key");
            }
            return new ServiceAccountKey(email, json.path("private_key_id").asString(null), privateKey(key));
        } catch (JacksonException | GeneralSecurityException | IllegalArgumentException _) {
            // Not passed on: a parser's message can quote what it read.
            throw new MoonStoreException(Problem.CREDENTIALS_INVALID, file + " isn't a service account's key file");
        }
    }

    private static PrivateKey privateKey(String pem) throws GeneralSecurityException {
        String base64 = pem.replaceAll("-----(BEGIN|END) PRIVATE KEY-----", "").replaceAll("\\s", "");
        return KeyFactory.getInstance("RSA").generatePrivate(new PKCS8EncodedKeySpec(Base64.getDecoder().decode(base64)));
    }

    /** What Google exchanges for an access token (RFC 7523). */
    String signedRequest(String scope, String audience, Instant now) {
        SignedJWT jwt = new SignedJWT(
                new JWSHeader.Builder(JWSAlgorithm.RS256).keyID(keyId).build(),
                new JWTClaimsSet.Builder()
                        .issuer(email)
                        .audience(audience)
                        .claim("scope", scope)
                        .issueTime(Date.from(now))
                        .expirationTime(Date.from(now.plus(LIFETIME)))
                        .build());
        try {
            jwt.sign(new RSASSASigner(privateKey));
        } catch (JOSEException e) {
            throw new MoonStoreException(Problem.CREDENTIALS_INVALID, "Can't sign with the key of " + email, e);
        }
        return jwt.serialize();
    }

    @Override
    public String toString() {
        return "ServiceAccountKey[" + email + "]";
    }
}
