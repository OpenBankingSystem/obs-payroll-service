package ua.obs.payroll.infrastructure.payment;

import java.math.BigInteger;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.KeyPair;
import java.security.KeyPairGenerator;
import java.security.SecureRandom;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.Date;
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

/** Ephemeral keys used only by transport tests. */
public final class PaymentTlsFixture implements AutoCloseable {
    public record Leaf(Path certificate, Path key) {}

    public final Path directory;
    public final Path authority;
    private final KeyPair authorityKey;
    private final X500Name issuer = new X500Name("CN=OBS payroll payment test-only CA");

    public PaymentTlsFixture() throws Exception {
        directory = Files.createTempDirectory("obs-payroll-payment-test-tls-");
        authorityKey = keyPair();
        authority = directory.resolve("ca.crt");
        JcaX509v3CertificateBuilder certificate = builder(issuer, authorityKey, issuer);
        certificate.addExtension(Extension.basicConstraints, true, new BasicConstraints(true));
        certificate.addExtension(Extension.keyUsage, true, new KeyUsage(KeyUsage.keyCertSign));
        write(authority, sign(certificate));
    }

    public Leaf leaf(String name, String... identities) throws Exception {
        KeyPair key = keyPair();
        JcaX509v3CertificateBuilder certificate = builder(new X500Name("CN=" + name), key, issuer);
        certificate.addExtension(Extension.basicConstraints, true, new BasicConstraints(false));
        certificate.addExtension(Extension.keyUsage, true, new KeyUsage(KeyUsage.digitalSignature | KeyUsage.keyEncipherment));
        certificate.addExtension(Extension.extendedKeyUsage, false,
                new ExtendedKeyUsage(new KeyPurposeId[] {KeyPurposeId.id_kp_serverAuth, KeyPurposeId.id_kp_clientAuth}));
        ArrayList<GeneralName> alternatives = new ArrayList<GeneralName>();
        alternatives.add(new GeneralName(GeneralName.dNSName, "localhost"));
        for (String identity : identities) alternatives.add(new GeneralName(GeneralName.uniformResourceIdentifier, identity));
        certificate.addExtension(Extension.subjectAlternativeName, false,
                new GeneralNames(alternatives.toArray(GeneralName[]::new)));
        Path certificateFile = directory.resolve(name + ".crt");
        Path keyFile = directory.resolve(name + ".key");
        write(certificateFile, sign(certificate));
        write(keyFile, new org.bouncycastle.util.io.pem.PemObject("PRIVATE KEY", key.getPrivate().getEncoded()));
        return new Leaf(certificateFile, keyFile);
    }

    private X509CertificateHolder sign(JcaX509v3CertificateBuilder certificate) throws Exception {
        return certificate.build(new JcaContentSignerBuilder("SHA256withRSA")
                .setProvider(new BouncyCastleProvider()).build(authorityKey.getPrivate()));
    }

    private static JcaX509v3CertificateBuilder builder(X500Name subject, KeyPair key, X500Name issuer) {
        Instant now = Instant.now();
        return new JcaX509v3CertificateBuilder(issuer, new BigInteger(120, new SecureRandom()),
                Date.from(now.minusSeconds(60)), Date.from(now.plusSeconds(3600)), subject, key.getPublic());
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
        try (java.util.stream.Stream<Path> paths = Files.walk(directory)) {
            for (Path path : paths.sorted(Comparator.reverseOrder()).toList()) Files.deleteIfExists(path);
        }
    }
}
