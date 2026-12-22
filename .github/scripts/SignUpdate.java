import java.io.ByteArrayInputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.KeyStore;
import java.security.MessageDigest;
import java.security.PrivateKey;
import java.security.Signature;
import java.security.cert.Certificate;
import java.util.Base64;
import java.util.HexFormat;

/**
 * Describes a Windows installer for the in-app updater and signs that with the
 * APK's key: writes nectar-windows.json and nectar-windows.json.sig next to it.
 * The app accepts only this key (desktop/update, UpdateManifest.verify).
 *
 * Usage: java SignUpdate.java <installer.msi> <version> <build> <channel>
 * The key comes from the same NECTAR_KEYSTORE_* variables as the APK's.
 */
public class SignUpdate {
    public static void main(String[] args) throws Exception {
        Path msi = Path.of(args[0]).toAbsolutePath();
        String version = args[1];
        int build = Integer.parseInt(args[2]);
        String channel = args[3];
        if (!version.matches("\\d+\\.\\d+\\.\\d+(-nightly\\.\\d+)?") || !channel.matches("nightly|stable")) {
            throw new IllegalArgumentException("Bad version or channel: " + version + " " + channel);
        }

        MessageDigest digest = MessageDigest.getInstance("SHA-256");
        try (var in = Files.newInputStream(msi)) {
            byte[] buffer = new byte[1 << 16];
            for (int n; (n = in.read(buffer)) > 0; ) digest.update(buffer, 0, n);
        }
        // "version" is only for Nectar 1.0.129 to 1.0.13x, from before versions
        // restarted at 0.0.1: they compare it with their own to find updates.
        byte[] manifest = """
            {"version": "1.0.%d", "name": "%s", "build": %d, "channel": "%s", "file": "%s", "sha256": "%s", "size": %d}
            """.formatted(build, version, build, channel, msi.getFileName(), HexFormat.of().formatHex(digest.digest()), Files.size(msi))
            .getBytes(StandardCharsets.UTF_8);

        KeyStore keys = KeyStore.getInstance("PKCS12");
        byte[] keystore = Base64.getMimeDecoder().decode(env("NECTAR_KEYSTORE_BASE64"));
        keys.load(new ByteArrayInputStream(keystore), env("NECTAR_KEYSTORE_PASSWORD").toCharArray());
        String alias = env("NECTAR_KEY_ALIAS");
        PrivateKey key = (PrivateKey) keys.getKey(alias, env("NECTAR_KEY_PASSWORD").toCharArray());
        Certificate certificate = keys.getCertificate(alias);
        if (key == null || certificate == null) throw new IllegalStateException("The keystore has no such key");

        Signature signer = Signature.getInstance(key.getAlgorithm().equals("EC") ? "SHA256withECDSA" : "SHA256withRSA");
        signer.initSign(key);
        signer.update(manifest);
        Base64.Encoder base64 = Base64.getEncoder();
        String signature = "{\"certificate\": \"%s\", \"signature\": \"%s\"}\n"
            .formatted(base64.encodeToString(certificate.getEncoded()), base64.encodeToString(signer.sign()));

        Files.write(msi.resolveSibling("nectar-windows.json"), manifest);
        Files.writeString(msi.resolveSibling("nectar-windows.json.sig"), signature);
        System.out.print(new String(manifest, StandardCharsets.UTF_8));
    }

    private static String env(String name) {
        String value = System.getenv(name);
        if (value == null || value.isEmpty()) throw new IllegalStateException(name + " is not set");
        return value;
    }
}
