/*
 * Licensed to the Apache Software Foundation (ASF) under one
 * or more contributor license agreements.  See the NOTICE file
 * distributed with this work for additional information
 * regarding copyright ownership.  The ASF licenses this file
 * to you under the Apache License, Version 2.0 (the
 * "License"); you may not use this file except in compliance
 * with the License.  You may obtain a copy of the License at
 *
 *     http://www.apache.org/licenses/LICENSE-2.0
 *
 * Unless required by applicable law or agreed to in writing, software
 * distributed under the License is distributed on an "AS IS" BASIS,
 * WITHOUT WARRANTIES OR CONDITIONS OF ANY KIND, either express or implied.
 * See the License for the specific language governing permissions and
 * limitations under the License.
 */

package org.apache.cassandra.distributed.test.auth;

import java.net.InetAddress;
import java.nio.file.Path;
import java.util.Map;

import com.datastax.driver.core.Session;

import org.junit.AfterClass;
import org.junit.ClassRule;
import org.junit.Test;
import org.junit.rules.TemporaryFolder;

import org.apache.cassandra.distributed.Cluster;
import org.apache.cassandra.distributed.api.Feature;
import org.apache.cassandra.distributed.api.ICluster;
import org.apache.cassandra.distributed.api.IInvokableInstance;
import org.apache.cassandra.distributed.test.JavaDriverUtils;
import org.apache.cassandra.distributed.test.TestBaseImpl;
import org.apache.cassandra.utils.tls.CertificateBuilder;
import org.apache.cassandra.utils.tls.CertificateBundle;

import static org.apache.cassandra.transport.TlsTestUtils.SERVER_KEYSTORE_PASSWORD;
import static org.apache.cassandra.transport.TlsTestUtils.SERVER_TRUSTSTORE_PASSWORD;
import static org.apache.cassandra.transport.TlsTestUtils.getSSLOptions;
import static org.assertj.core.api.Assertions.assertThat;

/** Verifies Subject-DN regex extraction through real TLS, identity mapping, and CQL authorization. */
public class X509CertificateRoleMappingTest extends TestBaseImpl
{
    private static final String TEST_ROLE = "x509_cn_test_role";
    private static final String TEST_IDENTITY = "Jeff Smith";

    @ClassRule
    public static TemporaryFolder tempFolder = new TemporaryFolder();

    private static ICluster<IInvokableInstance> cluster;
    private static CertificateBundle ca;
    private static Path truststore;
    private static Path clientKeystore;

    @org.junit.BeforeClass
    public static void setup() throws Exception
    {
        ca = new CertificateBuilder()
              .subject("CN=Arizona Test CA,OU=Certification Authority,O=Arizona Test")
              .alias("testca")
              .isCertificateAuthority(true)
              .buildSelfSigned();
        truststore = ca.toTempKeyStorePath(tempFolder.getRoot().toPath(),
                                           SERVER_TRUSTSTORE_PASSWORD.toCharArray(),
                                           SERVER_TRUSTSTORE_PASSWORD.toCharArray());

        CertificateBundle server = new CertificateBuilder()
                                   .subject("CN=localhost,OU=People,DC=sun.com,O=Arizona Test")
                                   .addSanDnsName(InetAddress.getLocalHost().getHostName())
                                   .buildIssuedBy(ca);
        Path serverKeystore = server.toTempKeyStorePath(tempFolder.getRoot().toPath(),
                                                        SERVER_KEYSTORE_PASSWORD.toCharArray(),
                                                        SERVER_KEYSTORE_PASSWORD.toCharArray());

        cluster = Cluster.build(1).withDynamicPortAllocation(true).withConfig(c -> c
            .set("authenticator.class_name", "org.apache.cassandra.auth.MutualTlsAuthenticator")
            .set("authenticator.parameters", Map.of(
                    "validator_class_name", "org.apache.cassandra.auth.X509CertificateValidator",
                    "identity_source", "subject_dn",
                    "identity_pattern", "(?:^|,)CN=([^,]+)(?:,|$)"))
            .set("role_manager", "CassandraRoleManager")
            .set("authorizer", "CassandraAuthorizer")
            .set("default_role_initializer.class_name", "org.apache.cassandra.auth.MutualTlsDefaultRoleInitializer")
            .set("default_role_initializer.parameters", Map.of("role", TEST_ROLE, "identity", TEST_IDENTITY))
            .set("client_encryption_options.enabled", "true")
            .set("client_encryption_options.require_client_auth", "true")
            .set("client_encryption_options.keystore", serverKeystore.toString())
            .set("client_encryption_options.keystore_password", SERVER_KEYSTORE_PASSWORD)
            .set("client_encryption_options.truststore", truststore.toString())
            .set("client_encryption_options.truststore_password", SERVER_TRUSTSTORE_PASSWORD)
            .set("client_encryption_options.require_endpoint_verification", "false")
            .with(Feature.NATIVE_PROTOCOL, Feature.GOSSIP, Feature.NETWORK))
            .start();

        CertificateBundle client = new CertificateBuilder()
                                   .subject("DC=COM,DC=Fabrikam,OU=Sales,CN=Jeff Smith")
                                   .clearSubjectAlternativeNames()
                                   .buildIssuedBy(ca);
        clientKeystore = client.toTempKeyStorePath(tempFolder.getRoot().toPath(),
                                                   SERVER_KEYSTORE_PASSWORD.toCharArray(),
                                                   SERVER_KEYSTORE_PASSWORD.toCharArray());
    }

    @AfterClass
    public static void teardown() throws Exception
    {
        if (cluster != null)
            cluster.close();
    }

    @Test
    public void certificateIdentityIsMappedToRoleAndAuthorized() throws Exception
    {
        try (com.datastax.driver.core.Cluster driver = JavaDriverUtils.create(cluster, null,
                                                                               builder -> builder.withSSL(getSSLOptions(clientKeystore, truststore)));
             Session session = driver.connect())
        {
            assertThat(session.execute("SELECT role FROM system_auth.roles WHERE role = ?", TEST_ROLE)
                              .one()
                              .getString("role"))
                .isEqualTo(TEST_ROLE);
        }
    }
}
