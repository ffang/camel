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
package org.apache.camel.component.xmlsecurity;

import java.security.KeyPair;
import java.security.KeyPairGenerator;
import java.security.Security;

import javax.xml.crypto.KeySelector;
import javax.xml.crypto.dsig.keyinfo.KeyInfo;
import javax.xml.crypto.dsig.keyinfo.KeyInfoFactory;

import org.w3c.dom.Node;

import org.apache.camel.Message;
import org.apache.camel.builder.RouteBuilder;
import org.apache.camel.component.mock.MockEndpoint;
import org.apache.camel.component.xmlsecurity.api.KeyAccessor;
import org.apache.camel.test.junit6.CamelTestSupport;
import org.bouncycastle.jce.provider.BouncyCastleProvider;
import org.junit.jupiter.api.Assumptions;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

/**
 * Tests ML-DSA (FIPS 204) sign-then-verify via the Camel xmlsecurity component.
 * <p>
 * All three ML-DSA parameter sets (44 / 65 / 87) are exercised. Tests are automatically skipped when BouncyCastle 1.81+
 * or Santuario 4.0.5+ is not on the classpath.
 */
public class PQCXmlSignatureTest extends CamelTestSupport {

    static final String ML_DSA_44_URI = "http://www.w3.org/2021/04/xmldsig-more#ml-dsa-44";
    static final String ML_DSA_65_URI = "http://www.w3.org/2021/04/xmldsig-more#ml-dsa-65";
    static final String ML_DSA_87_URI = "http://www.w3.org/2021/04/xmldsig-more#ml-dsa-87";

    private static final String PAYLOAD
            = "<?xml version=\"1.0\" encoding=\"UTF-8\"?>"
              + "<root xmlns=\"http://test/test\"><test>PQC Test Message</test></root>";

    private static boolean bcAndSantuarioAvailable;
    private static boolean bcInsertedByTest;

    private static KeyPair mlDsa44KeyPair;
    private static KeyPair mlDsa65KeyPair;
    private static KeyPair mlDsa87KeyPair;

    @BeforeAll
    static void setUpPQC() {
        if (Security.getProvider("BC") == null) {
            Security.insertProviderAt(new BouncyCastleProvider(), 2);
            bcInsertedByTest = true;
        }
        try {
            mlDsa44KeyPair = KeyPairGenerator.getInstance("ML-DSA-44", "BC").generateKeyPair();
            mlDsa65KeyPair = KeyPairGenerator.getInstance("ML-DSA-65", "BC").generateKeyPair();
            mlDsa87KeyPair = KeyPairGenerator.getInstance("ML-DSA-87", "BC").generateKeyPair();
            // Verify Santuario has ML-DSA support (requires 4.0.5+)
            Class.forName("org.apache.xml.security.algorithms.implementations.SignatureMLDSA");
            bcAndSantuarioAvailable = true;
        } catch (Exception e) {
            bcAndSantuarioAvailable = false;
        }
    }

    @BeforeEach
    void requireBCAndSantuario() {
        Assumptions.assumeTrue(bcAndSantuarioAvailable,
                "BouncyCastle 1.81+ and Santuario 4.0.5+ are required for ML-DSA tests");
    }

    @Override
    public void doPreSetup() {
        testConfigurationBuilder.withDisableJMX();
    }

    @Override
    protected RouteBuilder[] createRouteBuilders() {
        return new RouteBuilder[] {
                new RouteBuilder() {
                    public void configure() {
                        from("direct:mlDsa44")
                                .to("xmlsecurity-sign:mlDsa44?keyAccessor=#mlDsa44Accessor"
                                    + "&signatureAlgorithm=" + ML_DSA_44_URI)
                                .to("xmlsecurity-verify:mlDsa44?keySelector=#mlDsa44Selector")
                                .to("mock:result");
                    }
                },
                new RouteBuilder() {
                    public void configure() {
                        from("direct:mlDsa65")
                                .to("xmlsecurity-sign:mlDsa65?keyAccessor=#mlDsa65Accessor"
                                    + "&signatureAlgorithm=" + ML_DSA_65_URI)
                                .to("xmlsecurity-verify:mlDsa65?keySelector=#mlDsa65Selector")
                                .to("mock:result");
                    }
                },
                new RouteBuilder() {
                    public void configure() {
                        from("direct:mlDsa87")
                                .to("xmlsecurity-sign:mlDsa87?keyAccessor=#mlDsa87Accessor"
                                    + "&signatureAlgorithm=" + ML_DSA_87_URI)
                                .to("xmlsecurity-verify:mlDsa87?keySelector=#mlDsa87Selector")
                                .to("mock:result");
                    }
                }
        };
    }

    @Override
    protected void bindToRegistry(org.apache.camel.spi.Registry registry) {
        registry.bind("mlDsa44Accessor", keyAccessor(mlDsa44KeyPair));
        registry.bind("mlDsa44Selector", KeySelector.singletonKeySelector(mlDsa44KeyPair.getPublic()));
        registry.bind("mlDsa65Accessor", keyAccessor(mlDsa65KeyPair));
        registry.bind("mlDsa65Selector", KeySelector.singletonKeySelector(mlDsa65KeyPair.getPublic()));
        registry.bind("mlDsa87Accessor", keyAccessor(mlDsa87KeyPair));
        registry.bind("mlDsa87Selector", KeySelector.singletonKeySelector(mlDsa87KeyPair.getPublic()));
    }

    @Test
    void testMlDsa44SignAndVerify() throws Exception {
        MockEndpoint mock = setupMock();
        template.sendBody("direct:mlDsa44", PAYLOAD);
        MockEndpoint.assertIsSatisfied(context);
        mock.reset();
    }

    @Test
    void testMlDsa65SignAndVerify() throws Exception {
        MockEndpoint mock = setupMock();
        template.sendBody("direct:mlDsa65", PAYLOAD);
        MockEndpoint.assertIsSatisfied(context);
        mock.reset();
    }

    @Test
    void testMlDsa87SignAndVerify() throws Exception {
        MockEndpoint mock = setupMock();
        template.sendBody("direct:mlDsa87", PAYLOAD);
        MockEndpoint.assertIsSatisfied(context);
        mock.reset();
    }

    private MockEndpoint setupMock() {
        MockEndpoint mock = getMockEndpoint("mock:result");
        mock.expectedMessageCount(1);
        return mock;
    }

    private static KeyAccessor keyAccessor(KeyPair kp) {
        return new KeyAccessor() {
            @Override
            public KeySelector getKeySelector(Message message) {
                return KeySelector.singletonKeySelector(kp.getPrivate());
            }

            @Override
            public KeyInfo getKeyInfo(Message mess, Node messageBody, KeyInfoFactory keyInfoFactory) {
                return null;
            }
        };
    }
}
