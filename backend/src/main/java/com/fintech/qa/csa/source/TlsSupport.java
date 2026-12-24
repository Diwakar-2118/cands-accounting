package com.fintech.qa.csa.source;

import javax.net.ssl.KeyManagerFactory;
import javax.net.ssl.SSLContext;
import javax.net.ssl.TrustManager;
import javax.net.ssl.TrustManagerFactory;
import javax.net.ssl.X509TrustManager;
import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.net.URLDecoder;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.KeyFactory;
import java.security.KeyStore;
import java.security.PrivateKey;
import java.security.cert.Certificate;
import java.security.cert.CertificateFactory;
import java.security.cert.X509Certificate;
import java.security.spec.PKCS8EncodedKeySpec;
import java.util.ArrayList;
import java.util.Base64;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * TLS for the source MongoDB. The Java driver does not read tlsCAFile / tlsCertificateKeyFile /
 * tlsAllowInvalidCertificates from the connection string (mongosh and Node do), so they are taken out of the URI here
 * and turned into an SSLContext built from the PEM files: the CA bundle as trust store and the client certificate +
 * private key (PKCS#8 or PKCS#1 RSA) as key store.
 */
public final class TlsSupport {

    private static final Pattern PEM = Pattern.compile("-----BEGIN ([A-Z0-9 ]+)-----(.*?)-----END \\1-----", Pattern.DOTALL);
    private static final List<String> EXTRACTED = List.of("tlscafile", "tlscertificatekeyfile", "tlscertificatekeyfilepassword",
            "tlsallowinvalidcertificates", "sslcafile", "sslpemkeyfile");

    private TlsSupport() {
    }

    /** The connection string without the options the Java driver cannot use, plus those options. */
    public record Parsed(String uri, String caFile, String certificateKeyFile, String certificateKeyPassword,
                         boolean allowInvalidCertificates) {
    }

    public static Parsed extract(String uri) {
        if (uri == null) return new Parsed(null, null, null, null, false);
        int q = uri.indexOf('?');
        if (q < 0) return new Parsed(uri, null, null, null, false);
        Map<String, String> found = new LinkedHashMap<>();
        List<String> kept = new ArrayList<>();
        for (String part : uri.substring(q + 1).split("&")) {
            if (part.isEmpty()) continue;
            int eq = part.indexOf('=');
            String key = (eq < 0 ? part : part.substring(0, eq));
            if (EXTRACTED.contains(key.toLowerCase())) {
                found.put(key.toLowerCase(), eq < 0 ? "" : URLDecoder.decode(part.substring(eq + 1), StandardCharsets.UTF_8));
            } else {
                kept.add(part);
            }
        }
        String clean = uri.substring(0, q) + (kept.isEmpty() ? "" : "?" + String.join("&", kept));
        String ca = first(found.get("tlscafile"), found.get("sslcafile"));
        String cert = first(found.get("tlscertificatekeyfile"), found.get("sslpemkeyfile"));
        return new Parsed(clean, ca, cert, found.get("tlscertificatekeyfilepassword"),
                "true".equalsIgnoreCase(found.get("tlsallowinvalidcertificates")));
    }

    /** SSLContext from a CA bundle (or the JVM defaults) and an optional client certificate + key PEM file. */
    public static SSLContext context(String caFile, String certificateKeyFile, boolean allowInvalidCertificates) {
        try {
            TrustManager[] trust;
            if (allowInvalidCertificates) {
                trust = new TrustManager[] {new TrustAll()};
            } else if (caFile != null && !caFile.isBlank()) {
                KeyStore ts = KeyStore.getInstance("PKCS12");
                ts.load(null, null);
                int i = 0;
                for (X509Certificate c : certificates(read(caFile, "CA file"))) {
                    ts.setCertificateEntry("ca-" + i++, c);
                }
                if (i == 0) throw new IllegalArgumentException("CA file has no certificate: " + caFile);
                TrustManagerFactory tmf = TrustManagerFactory.getInstance(TrustManagerFactory.getDefaultAlgorithm());
                tmf.init(ts);
                trust = tmf.getTrustManagers();
            } else {
                trust = null;   // JVM default trust store
            }
            KeyManagerFactory kmf = null;
            if (certificateKeyFile != null && !certificateKeyFile.isBlank()) {
                String pem = read(certificateKeyFile, "client certificate / key file");
                List<X509Certificate> chain = certificates(pem);
                PrivateKey key = privateKey(pem);
                if (chain.isEmpty() || key == null) {
                    throw new IllegalArgumentException("Client PEM file must contain a certificate and a private key: " + certificateKeyFile);
                }
                KeyStore ks = KeyStore.getInstance("PKCS12");
                ks.load(null, null);
                char[] pw = new char[0];
                ks.setKeyEntry("client", key, pw, chain.toArray(new Certificate[0]));
                kmf = KeyManagerFactory.getInstance(KeyManagerFactory.getDefaultAlgorithm());
                kmf.init(ks, pw);
            }
            SSLContext ctx = SSLContext.getInstance("TLS");
            ctx.init(kmf == null ? null : kmf.getKeyManagers(), trust, null);
            return ctx;
        } catch (IllegalArgumentException e) {
            throw e;
        } catch (Exception e) {
            throw new IllegalArgumentException("TLS setup failed: " + e.getMessage(), e);
        }
    }

    private static String read(String file, String what) {
        Path p = Path.of(file.trim());
        if (!Files.isRegularFile(p)) {
            throw new IllegalArgumentException(what + " not found: " + file);
        }
        try {
            return Files.readString(p, StandardCharsets.US_ASCII);
        } catch (IOException e) {
            throw new IllegalArgumentException("Cannot read " + what + " " + file + ": " + e.getMessage());
        }
    }

    static List<X509Certificate> certificates(String pem) throws Exception {
        CertificateFactory cf = CertificateFactory.getInstance("X.509");
        List<X509Certificate> out = new ArrayList<>();
        Matcher m = PEM.matcher(pem);
        while (m.find()) {
            if (m.group(1).equals("CERTIFICATE")) {
                out.add((X509Certificate) cf.generateCertificate(new ByteArrayInputStream(der(m.group(2)))));
            }
        }
        return out;
    }

    static PrivateKey privateKey(String pem) throws Exception {
        Matcher m = PEM.matcher(pem);
        while (m.find()) {
            String type = m.group(1);
            if (type.equals("PRIVATE KEY")) {
                byte[] der = der(m.group(2));
                for (String alg : new String[] {"RSA", "EC", "Ed25519"}) {
                    try {
                        return KeyFactory.getInstance(alg).generatePrivate(new PKCS8EncodedKeySpec(der));
                    } catch (Exception ignored) {
                        // try the next algorithm
                    }
                }
                throw new IllegalArgumentException("Unsupported private key algorithm in PEM");
            }
            if (type.equals("RSA PRIVATE KEY")) {
                return KeyFactory.getInstance("RSA").generatePrivate(new PKCS8EncodedKeySpec(pkcs1ToPkcs8(der(m.group(2)))));
            }
            if (type.equals("ENCRYPTED PRIVATE KEY")) {
                throw new IllegalArgumentException("Encrypted private keys are not supported – provide an unencrypted PEM");
            }
        }
        return null;
    }

    private static byte[] der(String base64Body) {
        return Base64.getMimeDecoder().decode(base64Body.replaceAll("[^A-Za-z0-9+/=]", ""));
    }

    /** Wraps a PKCS#1 RSAPrivateKey in a PKCS#8 PrivateKeyInfo. */
    static byte[] pkcs1ToPkcs8(byte[] pkcs1) {
        byte[] algId = {0x30, 0x0d, 0x06, 0x09, 0x2a, (byte) 0x86, 0x48, (byte) 0x86, (byte) 0xf7, 0x0d, 0x01, 0x01, 0x01, 0x05, 0x00};
        byte[] version = {0x02, 0x01, 0x00};
        byte[] octet = concat(new byte[] {0x04}, length(pkcs1.length), pkcs1);
        byte[] body = concat(version, algId, octet);
        return concat(new byte[] {0x30}, length(body.length), body);
    }

    private static byte[] length(int len) {
        if (len < 0x80) return new byte[] {(byte) len};
        if (len < 0x100) return new byte[] {(byte) 0x81, (byte) len};
        if (len < 0x10000) return new byte[] {(byte) 0x82, (byte) (len >> 8), (byte) len};
        return new byte[] {(byte) 0x83, (byte) (len >> 16), (byte) (len >> 8), (byte) len};
    }

    private static byte[] concat(byte[]... parts) {
        int n = 0;
        for (byte[] p : parts) n += p.length;
        byte[] out = new byte[n];
        int i = 0;
        for (byte[] p : parts) {
            System.arraycopy(p, 0, out, i, p.length);
            i += p.length;
        }
        return out;
    }

    private static String first(String a, String b) {
        return a != null && !a.isBlank() ? a : b;
    }

    /** Only when the connection explicitly asks for tlsAllowInvalidCertificates=true (reported as a warning). */
    private static final class TrustAll implements X509TrustManager {
        @Override public void checkClientTrusted(X509Certificate[] chain, String authType) { }
        @Override public void checkServerTrusted(X509Certificate[] chain, String authType) { }
        @Override public X509Certificate[] getAcceptedIssuers() { return new X509Certificate[0]; }
    }
}
