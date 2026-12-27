package ua.obs.payroll.support;

import java.math.BigInteger;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.KeyPair;
import java.security.KeyPairGenerator;
import java.security.SecureRandom;
import java.time.Instant;
import java.util.Comparator;
import java.util.Date;
import java.util.stream.Stream;
import org.bouncycastle.asn1.x500.X500Name;
import org.bouncycastle.asn1.x509.BasicConstraints;
import org.bouncycastle.asn1.x509.ExtendedKeyUsage;
import org.bouncycastle.asn1.x509.Extension;
import org.bouncycastle.asn1.x509.GeneralName;
import org.bouncycastle.asn1.x509.GeneralNames;
import org.bouncycastle.asn1.x509.KeyPurposeId;
import org.bouncycastle.asn1.x509.KeyUsage;
import org.bouncycastle.cert.X509CertificateHolder;
import org.bouncycastle.cert.jcajce.JcaX509v3CertificateBuilder;
import org.bouncycastle.jce.provider.BouncyCastleProvider;
import org.bouncycastle.openssl.jcajce.JcaPEMWriter;
import org.bouncycastle.operator.jcajce.JcaContentSignerBuilder;
import org.bouncycastle.util.io.pem.PemObject;

/** Ephemeral CA and distinct workload keys used only by transport tests. */
public final class PayrollTlsMaterial implements AutoCloseable {
    public record Leaf(Path certificate, Path key) {
    }

    public final Path directory;
    public final Path caCertificate;
    public final Leaf server;
    public final Leaf client;
    private final KeyPair caKey;
    private final X500Name issuer = new X500Name("CN=Payroll transport test CA");

    public PayrollTlsMaterial() throws Exception {
        directory = Files.createTempDirectory("payroll-transport-tls-");
        caKey = keyPair();
        caCertificate = directory.resolve("ca.crt");
        JcaX509v3CertificateBuilder builder = builder(issuer, caKey, issuer);
        builder.addExtension(Extension.basicConstraints, true, new BasicConstraints(true));
        builder.addExtension(Extension.keyUsage, true, new KeyUsage(KeyUsage.keyCertSign));
        write(caCertificate, sign(builder));
        server = leaf("server", "spiffe://payroll.test/dependency");
        client = leaf("client", "spiffe://payroll.test/payroll-service");
    }

    public Leaf leaf(String name, String... identities) throws Exception {
        KeyPair pair = keyPair();
        JcaX509v3CertificateBuilder builder = builder(new X500Name("CN=" + name), pair, issuer);
        builder.addExtension(Extension.basicConstraints, true, new BasicConstraints(false));
        builder.addExtension(Extension.keyUsage, true, new KeyUsage(KeyUsage.digitalSignature | KeyUsage.keyEncipherment));
        builder.addExtension(Extension.extendedKeyUsage, false,
                new ExtendedKeyUsage(new KeyPurposeId[] {KeyPurposeId.id_kp_serverAuth, KeyPurposeId.id_kp_clientAuth}));
        GeneralName[] sans = new GeneralName[identities.length + 1];
        sans[0] = new GeneralName(GeneralName.dNSName, "localhost");
        for (int index = 0; index < identities.length; index++) {
            sans[index + 1] = new GeneralName(GeneralName.uniformResourceIdentifier, identities[index]);
        }
        builder.addExtension(Extension.subjectAlternativeName, false, new GeneralNames(sans));
        Path certificate = directory.resolve(name + ".crt");
        Path key = directory.resolve(name + ".key");
        write(certificate, sign(builder));
        write(key, new PemObject("PRIVATE KEY", pair.getPrivate().getEncoded()));
        return new Leaf(certificate, key);
    }

    private X509CertificateHolder sign(JcaX509v3CertificateBuilder builder) throws Exception {
        return builder.build(new JcaContentSignerBuilder("SHA256withRSA")
                .setProvider(new BouncyCastleProvider()).build(caKey.getPrivate()));
    }

    private static JcaX509v3CertificateBuilder builder(X500Name subject, KeyPair pair, X500Name issuer) {
        Instant now = Instant.now();
        return new JcaX509v3CertificateBuilder(issuer, new BigInteger(120, new SecureRandom()),
                Date.from(now.minusSeconds(60)), Date.from(now.plusSeconds(3600)), subject, pair.getPublic());
    }

    private static KeyPair keyPair() throws Exception {
        KeyPairGenerator generator = KeyPairGenerator.getInstance("RSA");
        generator.initialize(2048);
        return generator.generateKeyPair();
    }

    private static void write(Path path, Object object) throws Exception {
        try (JcaPEMWriter writer = new JcaPEMWriter(Files.newBufferedWriter(path))) {
            writer.writeObject(object);
        }
    }

    @Override
    public void close() throws Exception {
        try (Stream<Path> files = Files.walk(directory)) {
            for (Path path : files.sorted(Comparator.reverseOrder()).toList()) {
                Files.deleteIfExists(path);
            }
        }
    }
}
