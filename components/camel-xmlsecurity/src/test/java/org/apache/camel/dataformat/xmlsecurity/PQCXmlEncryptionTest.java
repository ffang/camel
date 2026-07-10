/*
 * Licensed to the Apache Software Foundation (ASF) under one or more
 * contributor license agreements.  See the NOTICE file distributed with
 * this work for additional information regarding copyright ownership.
 * The ASF licenses this file to You under the Apache License, Version 2.0
 * (the "License"); you may not use this file except in compliance with
 * the License.  You may obtain a copy of the License at
 *
 *      http://www.apache.org/licenses/LICENSE-2.0
 *
 * Unless required by applicable law or agreed to in writing, software
 * distributed under the License is distributed on an "AS IS" BASIS,
 * WITHOUT WARRANTIES OR CONDITIONS OF ANY KIND, either express or implied.
 * See the License for the specific language governing permissions and
 * limitations under the License.
 */
package org.apache.camel.dataformat.xmlsecurity;

import java.io.OutputStream;
import java.math.BigInteger;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.KeyPair;
import java.security.KeyPairGenerator;
import java.security.KeyStore;
import java.security.Security;
import java.security.cert.X509Certificate;
import java.security.spec.ECGenParameterSpec;
import java.util.Date;

import javax.xml.transform.OutputKeys;

import org.apache.camel.builder.RouteBuilder;
import org.apache.camel.converter.jaxp.XmlConverter;
import org.apache.camel.support.jsse.KeyStoreParameters;
import org.apache.camel.test.junit6.CamelTestSupport;
import org.apache.xml.security.encryption.XMLCipher;
import org.bouncycastle.asn1.x500.X500Name;
import org.bouncycastle.cert.X509v3CertificateBuilder;
import org.bouncycastle.cert.jcajce.JcaX509CertificateConverter;
import org.bouncycastle.cert.jcajce.JcaX509v3CertificateBuilder;
import org.bouncycastle.jce.provider.BouncyCastleProvider;
import org.bouncycastle.operator.ContentSigner;
import org.bouncycastle.operator.jcajce.JcaContentSignerBuilder;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.Assumptions;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

/**
 * Tests ML-KEM (FIPS 203) encrypt-then-decrypt via the Camel XMLSecurity data format.
 * <p>
 * ML-KEM-768 is used as the key transport algorithm and AES-256-GCM as the content cipher. Tests are skipped
 * automatically when BouncyCastle 1.81+ is not available.
 */
public class PQCXmlEncryptionTest extends CamelTestSupport {

    private static final String ALIAS = "mlkem-test";
    private static final char[] KS_PASSWORD = "pqctest".toCharArray();

    private static boolean bcAvailable;
    private static boolean bcInsertedByTest;

    /** Temp file holding the certificate (public key) for encryption. */
    private static Path trustStorePath;
    /** Temp file holding the private key for decryption. */
    private static Path keyStorePath;

    private final TestHelper xmlsecTestHelper = new TestHelper();

    @BeforeAll
    static void setUpPQCKeyMaterial() throws Exception {
        if (Security.getProvider("BC") == null) {
            Security.insertProviderAt(new BouncyCastleProvider(), 2);
            bcInsertedByTest = true;
        }
        try {
            KeyPair kemKP = KeyPairGenerator.getInstance("ML-KEM-768", "BC").generateKeyPair();

            // Self-signed cert (EC key signs on behalf of the ML-KEM subject)
            KeyPairGenerator ecGen = KeyPairGenerator.getInstance("EC", "BC");
            ecGen.initialize(new ECGenParameterSpec("P-256"));
            KeyPair sigKP = ecGen.generateKeyPair();

            X500Name subject = new X500Name("CN=ML-KEM-768 Test, O=Camel PQC Test");
            Date notBefore = new Date();
            Date notAfter = new Date(notBefore.getTime() + 365L * 86_400_000L);
            X509v3CertificateBuilder certBuilder = new JcaX509v3CertificateBuilder(
                    subject, BigInteger.ONE, notBefore, notAfter, subject, kemKP.getPublic());
            ContentSigner signer = new JcaContentSignerBuilder("SHA256withECDSA")
                    .setProvider("BC").build(sigKP.getPrivate());
            X509Certificate cert = new JcaX509CertificateConverter()
                    .setProvider("BC").getCertificate(certBuilder.build(signer));

            // Trust store: holds only the certificate (public key) used during encryption
            KeyStore trustStore = KeyStore.getInstance("PKCS12", "BC");
            trustStore.load(null, KS_PASSWORD);
            trustStore.setCertificateEntry(ALIAS, cert);
            trustStorePath = Files.createTempFile("mlkem-trust", ".p12");
            try (OutputStream os = Files.newOutputStream(trustStorePath)) {
                trustStore.store(os, KS_PASSWORD);
            }

            // Key store: holds the private key + certificate used during decryption
            KeyStore keyStore = KeyStore.getInstance("PKCS12", "BC");
            keyStore.load(null, KS_PASSWORD);
            keyStore.setKeyEntry(ALIAS, kemKP.getPrivate(), KS_PASSWORD,
                    new java.security.cert.Certificate[] { cert });
            keyStorePath = Files.createTempFile("mlkem-key", ".p12");
            try (OutputStream os = Files.newOutputStream(keyStorePath)) {
                keyStore.store(os, KS_PASSWORD);
            }

            bcAvailable = true;
        } catch (Exception e) {
            bcAvailable = false;
        }
    }

    @AfterAll
    static void tearDown() throws Exception {
        if (trustStorePath != null) {
            Files.deleteIfExists(trustStorePath);
        }
        if (keyStorePath != null) {
            Files.deleteIfExists(keyStorePath);
        }
        if (bcInsertedByTest) {
            Security.removeProvider("BC");
        }
    }

    @BeforeEach
    void requireBC() {
        Assumptions.assumeTrue(bcAvailable, "BouncyCastle 1.81+ is required for ML-KEM tests");
    }

    @Override
    public boolean isUseRouteBuilder() {
        return false;
    }

    @Override
    public void doPostSetup() {
        context.getGlobalOptions().put(XmlConverter.OUTPUT_PROPERTIES_PREFIX + OutputKeys.ENCODING, "UTF-8");
    }

    private KeyStoreParameters trustStoreParams() {
        KeyStoreParameters p = new KeyStoreParameters();
        p.setResource("file:" + trustStorePath.toAbsolutePath());
        p.setPassword(new String(KS_PASSWORD));
        p.setType("PKCS12");
        p.setProvider("BC");
        p.setCamelContext(context);
        return p;
    }

    private KeyStoreParameters keyStoreParams() {
        KeyStoreParameters p = new KeyStoreParameters();
        p.setResource("file:" + keyStorePath.toAbsolutePath());
        p.setPassword(new String(KS_PASSWORD));
        p.setType("PKCS12");
        p.setProvider("BC");
        p.setCamelContext(context);
        return p;
    }

    @Test
    void testMlKem768EncryptAndDecrypt() throws Exception {
        context.addRoutes(new RouteBuilder() {
            public void configure() {
                XMLSecurityDataFormat encFormat = new XMLSecurityDataFormat();
                encFormat.setKeyCipherAlgorithm(XMLSecurityDataFormat.ML_KEM_768);
                encFormat.setXmlCipherAlgorithm(XMLCipher.AES_256_GCM);
                encFormat.setKeyOrTrustStoreParameters(trustStoreParams());
                encFormat.setRecipientKeyAlias(ALIAS);

                XMLSecurityDataFormat decFormat = new XMLSecurityDataFormat();
                decFormat.setKeyCipherAlgorithm(XMLSecurityDataFormat.ML_KEM_768);
                decFormat.setXmlCipherAlgorithm(XMLCipher.AES_256_GCM);
                decFormat.setKeyOrTrustStoreParameters(keyStoreParams());
                decFormat.setRecipientKeyAlias(ALIAS);

                from("direct:start")
                        .marshal(encFormat)
                        .to("mock:encrypted")
                        .unmarshal(decFormat)
                        .to("mock:decrypted");
            }
        });
        xmlsecTestHelper.testDecryption(context);
    }

    @Test
    void testMlKem768EncryptionProducesEncryptedData() throws Exception {
        context.addRoutes(new RouteBuilder() {
            public void configure() {
                XMLSecurityDataFormat encFormat = new XMLSecurityDataFormat();
                encFormat.setKeyCipherAlgorithm(XMLSecurityDataFormat.ML_KEM_768);
                encFormat.setXmlCipherAlgorithm(XMLCipher.AES_256_GCM);
                encFormat.setKeyOrTrustStoreParameters(trustStoreParams());
                encFormat.setRecipientKeyAlias(ALIAS);

                from("direct:start")
                        .marshal(encFormat)
                        .to("mock:encrypted");
            }
        });
        xmlsecTestHelper.testEncryption(context);
    }
}
