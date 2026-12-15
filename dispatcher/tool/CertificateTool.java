/*
 * This source file is part of Cube.
 *
 * Copyright (c) 2026 Ambrose Xu.
 */

import javax.naming.ldap.Rdn;
import java.io.Console;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.IDN;
import java.net.InetAddress;
import java.nio.charset.StandardCharsets;
import java.nio.file.DirectoryStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.nio.file.attribute.PosixFileAttributeView;
import java.nio.file.attribute.PosixFilePermissions;
import java.security.Key;
import java.security.KeyStore;
import java.security.PrivateKey;
import java.security.cert.Certificate;
import java.security.cert.CertificateFactory;
import java.security.cert.X509Certificate;
import java.time.LocalDate;
import java.time.ZoneOffset;
import java.time.temporal.ChronoUnit;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Base64;
import java.util.Collections;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Set;

/** JDK 8 下独立运行的 dispatcher 证书工具。 */
public final class CertificateTool {
    private static final String SERVER = "cube-rest";
    private static final String CA = "cube-ca";
    private static final String SERVER_PASSWORD = "CUBE_CERT_PASSWORD";
    private static final String CA_PASSWORD = "CUBE_CA_PASSWORD";
    private static final String IMPORT_PASSWORD = "CUBE_P12_PASSWORD";
    private static final String TLS_SERVER_AUTH = "1.3.6.1.5.5.7.3.1";

    public static void main(String[] args) {
        if (args.length == 0 || "--help".equals(args[0])) {
            System.out.println("java -jar cube-cert.jar self   <directory> <10y|180d> <host> [host ...]");
            System.out.println("java -jar cube-cert.jar ca     <directory> <15y|3650d> <CA name>");
            System.out.println("java -jar cube-cert.jar issue  <directory> <1y|180d> <ca.jks> <host> [host ...]");
            System.out.println("java -jar cube-cert.jar import <directory> <server.p12> [alias]");
            return;
        }
        try {
            run(args);
        } catch (Exception e) {
            System.err.println("Certificate creation failed: " + e.getMessage());
            System.exit(1);
        }
    }

    private static boolean validArguments(String[] args) {
        switch (args[0]) {
            case "self": return args.length >= 4;
            case "ca": return args.length == 4;
            case "issue": return args.length >= 5;
            case "import": return args.length == 3 || args.length == 4;
            default: return false;
        }
    }

    private static void run(String[] args) throws Exception {
        if (!validArguments(args)) {
            throw new IllegalArgumentException("Invalid arguments. Run with --help.");
        }
        boolean ca = "ca".equals(args[0]);
        Path output = Paths.get(args[1]).toAbsolutePath().normalize();
        String name = ca ? "ca" : "server";
        Path store = output.resolve(name + ".jks");
        Path certificate = output.resolve(name + ".crt");
        Files.createDirectories(output);
        if (Files.exists(store) || Files.exists(certificate)) {
            throw new IOException("Certificate already exists. Choose a new directory: " + output);
        }

        String password = password(ca ? CA_PASSWORD : SERVER_PASSWORD);
        if (password.length() < 6) throw new IllegalArgumentException("JKS requires at least 6 characters");
        Path work = Files.createTempDirectory(output, ".cube-cert-");
        try {
            Path jks = work.resolve(name + ".jks");
            if ("import".equals(args[0])) {
                importPkcs12(jks, password, Paths.get(args[2]), args.length == 4 ? args[3] : null);
            } else {
                generate(jks, password, args);
            }

            KeyStore result = load(jks, "JKS", password);
            String alias = ca ? CA : SERVER;
            if (!(result.getKey(alias, password.toCharArray()) instanceof PrivateKey)) {
                throw new IllegalArgumentException("Missing private key");
            }
            X509Certificate leaf = (X509Certificate) result.getCertificate(alias);
            leaf.checkValidity();
            List<String> usage = leaf.getExtendedKeyUsage();
            if (!ca && (leaf.getBasicConstraints() >= 0 || leaf.getSubjectAlternativeNames() == null
                    || usage != null && !usage.contains(TLS_SERVER_AUTH))) {
                throw new IllegalArgumentException("Expected a TLS server certificate with SAN");
            }
            publish(jks, store, certificate, leaf);
            System.out.println(store + "\n" + certificate);
            System.out.println(leaf.getSubjectX500Principal() + "  " + leaf.getNotBefore() + " - " + leaf.getNotAfter());
            if (!ca) System.out.println("SAN: " + leaf.getSubjectAlternativeNames());
        } finally {
            try (DirectoryStream<Path> entries = Files.newDirectoryStream(work)) {
                for (Path entry : entries) Files.delete(entry);
            }
            Files.delete(work);
        }
    }

    private static void generate(Path jks, String password, String[] args) throws Exception {
        boolean ca = "ca".equals(args[0]);
        boolean signing = "issue".equals(args[0]);
        int firstHost = signing ? 4 : 3;
        String commonName = ca ? args[3] : IDN.toASCII(args[firstHost]);
        List<String> options = new ArrayList<>();
        Collections.addAll(options, "-validity", Integer.toString(validityDays(args[2])));
        if (ca) {
            Collections.addAll(options, "-ext", "BC:critical=ca:true,pathlen:0",
                    "-ext", "KU:critical=keyCertSign,cRLSign");
        } else {
            Collections.addAll(options, "-ext", "BC:critical=ca:false", "-ext", "EKU=serverAuth",
                    "-ext", "KU:critical=digitalSignature,keyEncipherment", "-ext", san(args, firstHost));
        }
        keytool(jks, ca ? CA : SERVER, password, options, "-genkeypair",
                "-keyalg", "RSA", "-keysize", "3072", "-sigalg", "SHA256withRSA",
                "-dname", "CN=" + Rdn.escapeValue(commonName));
        if (signing) sign(jks, password, Paths.get(args[3]), options);
    }

    private static void publish(Path jks, Path store, Path certificate, X509Certificate leaf) throws Exception {
        String pem = Base64.getMimeEncoder(64, new byte[]{'\n'}).encodeToString(leaf.getEncoded());
        if (Files.getFileAttributeView(jks, PosixFileAttributeView.class) != null) {
            Files.setPosixFilePermissions(jks, PosixFilePermissions.fromString("rw-------"));
        }
        // 原子占用公开证书文件名，同一目录的并发签发只能有一次成功。
        Files.createFile(certificate);
        try {
            Files.write(certificate, Arrays.asList("-----BEGIN CERTIFICATE-----", pem,
                    "-----END CERTIFICATE-----"), StandardCharsets.US_ASCII);
            Files.move(jks, store);
        } catch (IOException e) {
            Files.deleteIfExists(certificate);
            throw e;
        }
    }

    private static int validityDays(String duration) {
        if (!duration.matches("[1-9][0-9]*[dy]")) {
            throw new IllegalArgumentException("Use a duration such as 10y or 180d");
        }
        int count = Integer.parseInt(duration.substring(0, duration.length() - 1));
        if (duration.endsWith("d")) return count;
        LocalDate today = LocalDate.now(ZoneOffset.UTC);
        return Math.toIntExact(ChronoUnit.DAYS.between(today, today.plusYears(count)));
    }

    private static String san(String[] args, int first) throws Exception {
        Set<String> entries = new LinkedHashSet<>();
        for (int i = first; i < args.length; ++i) {
            String host = args[i];
            if (host.matches("[0-9.]+") || host.contains(":")) {
                if (!host.matches("[0-9a-fA-F:.]+") || !host.contains(":") && host.split("\\.", -1).length != 4) {
                    throw new IllegalArgumentException("Invalid IP: " + host);
                }
                entries.add("IP:" + InetAddress.getByName(host).getHostAddress());
            } else {
                String dns = IDN.toASCII(host, IDN.USE_STD3_ASCII_RULES);
                if (dns.isEmpty() || dns.length() > 253 || dns.endsWith(".")) {
                    throw new IllegalArgumentException("Invalid DNS name: " + host);
                }
                entries.add("DNS:" + dns.toLowerCase(Locale.ROOT));
            }
        }
        return "SAN=" + String.join(",", entries);
    }

    private static void sign(Path jks, String password, Path caFile, List<String> options) throws Exception {
        String caPassword = password(CA_PASSWORD);
        KeyStore signer = load(caFile, "JKS", caPassword);
        X509Certificate root = (X509Certificate) signer.getCertificate(CA);
        if (root == null || root.getBasicConstraints() < 0) throw new IllegalArgumentException("Invalid cube-ca");
        root.checkValidity();
        Path csr = jks.resolveSibling("server.csr");
        Path reply = jks.resolveSibling("reply.crt");
        keytool(jks, SERVER, password, Collections.emptyList(), "-certreq", "-file", csr.toString());
        keytool(caFile, CA, caPassword, options, "-gencert", "-sigalg", "SHA256withRSA",
                "-infile", csr.toString(), "-outfile", reply.toString());
        try (InputStream input = Files.newInputStream(reply)) {
            X509Certificate leaf = (X509Certificate) CertificateFactory.getInstance("X.509").generateCertificate(input);
            leaf.verify(root.getPublicKey());
            root.checkValidity(leaf.getNotAfter());
            KeyStore server = load(jks, "JKS", password);
            save(jks, password, server.getKey(SERVER, password.toCharArray()), new Certificate[]{leaf, root});
        }
    }

    private static void importPkcs12(Path jks, String password, Path source, String alias) throws Exception {
        String sourcePassword = password(IMPORT_PASSWORD);
        KeyStore input = load(source, "PKCS12", sourcePassword);
        if (alias == null) {
            for (String candidate : Collections.list(input.aliases())) {
                if (input.isKeyEntry(candidate)) {
                    if (alias != null) throw new IllegalArgumentException("Multiple keys. Specify the PKCS#12 alias.");
                    alias = candidate;
                }
            }
        }
        if (alias == null || !input.isKeyEntry(alias)) throw new IllegalArgumentException("No matching key in PKCS#12");
        save(jks, password, input.getKey(alias, sourcePassword.toCharArray()), input.getCertificateChain(alias));
    }

    private static KeyStore load(Path file, String type, String password) throws Exception {
        KeyStore store = KeyStore.getInstance(type);
        try (InputStream input = Files.newInputStream(file)) {
            store.load(input, password.toCharArray());
        }
        return store;
    }

    private static void save(Path file, String password, Key key, Certificate[] chain) throws Exception {
        KeyStore store = KeyStore.getInstance("JKS");
        store.load(null, null);
        store.setKeyEntry(SERVER, key, password.toCharArray(), chain);
        try (OutputStream output = Files.newOutputStream(file)) {
            store.store(output, password.toCharArray());
        }
    }

    private static String password(String variable) {
        String value = System.getenv(variable);
        if (value != null) return value;
        Console console = System.console();
        if (console == null) throw new IllegalArgumentException("Set " + variable + " or use an interactive console");
        char[] entered = console.readPassword("%s: ", variable);
        if (entered == null) throw new IllegalArgumentException("Password input cancelled");
        return new String(entered);
    }

    private static void keytool(Path file, String alias, String password, List<String> options,
                                String... arguments) throws Exception {
        String executable = java.io.File.separatorChar == '\\' ? "keytool.exe" : "keytool";
        Path program = Paths.get(System.getProperty("java.home"), "bin", executable);
        ProcessBuilder builder = new ProcessBuilder(program.toString(), "-J-Duser.timezone=UTC", "-J-Duser.language=en");
        builder.command().addAll(Arrays.asList(arguments));
        builder.command().addAll(options);
        Collections.addAll(builder.command(), "-alias", alias, "-keystore", file.toString(),
                "-storetype", "JKS", "-storepass:env", "CUBE_KEYTOOL_PASSWORD",
                "-keypass:env", "CUBE_KEYTOOL_PASSWORD");
        builder.environment().put("CUBE_KEYTOOL_PASSWORD", password);
        Process process = builder.inheritIO().start();
        if (process.waitFor() != 0) throw new IOException("keytool " + arguments[0] + " failed");
    }
}
