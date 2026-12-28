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

package org.apache.cassandra.auth;

import java.security.cert.Certificate;
import java.security.cert.X509Certificate;
import java.util.Map;

import org.junit.Test;

import org.apache.cassandra.exceptions.AuthenticationException;
import org.apache.cassandra.utils.tls.CertificateBuilder;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.fail;

public class X509CertificateValidatorTest
{
    @Test
    public void extractsCommonNameFromSubject() throws Exception
    {
        X509CertificateValidator validator = new X509CertificateValidator(Map.of("identity_source", "subject_cn"));

        assertEquals("Jeff Smith", validator.identity(new Certificate[]{ certificate("DC=COM,DC=Fabrikam,OU=Sales,CN=Jeff Smith") }));
    }

    @Test
    public void extractsCanonicalSubjectDn() throws Exception
    {
        X509CertificateValidator validator = new X509CertificateValidator(Map.of("identity_source", "subject_dn"));

        X509Certificate certificate = certificate("DC=COM,DC=Fabrikam,OU=Sales,CN=Jeff Smith");
        assertEquals(certificate.getSubjectX500Principal().getName(javax.security.auth.x500.X500Principal.RFC2253),
                     validator.identity(new Certificate[]{ certificate }));
    }

    @Test
    public void extractsIdentityWithSubjectPattern() throws Exception
    {
        X509CertificateValidator validator = new X509CertificateValidator(Map.of(
                "identity_source", "subject_dn",
                "identity_pattern", "(?:^|,)CN=([^,]+)(?:,|$)"));

        assertEquals("Jeff Smith", validator.identity(new Certificate[]{ certificate("DC=COM,DC=Fabrikam,OU=Sales,CN=Jeff Smith") }));
    }

    @Test
    public void extractsUriSan() throws Exception
    {
        X509CertificateValidator validator = new X509CertificateValidator(Map.of("identity_source", "san_uri"));
        CertificateBuilder builder = new CertificateBuilder()
                                      .subject("CN=John Doe,CN=Users,DC=example,DC=com")
                                      .addSanUriName("spiffe://example.com/users/john.doe");

        assertEquals("spiffe://example.com/users/john.doe",
                     validator.identity(new Certificate[]{ builder.buildSelfSigned().certificate() }));
    }

    @Test
    public void extractsDnsSan() throws Exception
    {
        X509CertificateValidator validator = new X509CertificateValidator(Map.of("identity_source", "san_dns"));
        CertificateBuilder builder = new CertificateBuilder()
                                      .subject("CN=admin,DC=abc,DC=com")
                                      .addSanDnsName("admin.example.com");

        assertEquals("admin.example.com",
                     validator.identity(new Certificate[]{ builder.buildSelfSigned().certificate() }));
    }

    @Test
    public void extractsEmailSan() throws Exception
    {
        X509CertificateValidator validator = new X509CertificateValidator(Map.of("identity_source", "san_email"));
        CertificateBuilder builder = new CertificateBuilder()
                                      .subject("CN=John Doe,OU=People,DC=sun.com")
                                      .addSanEmailName("john.doe@example.com");

        assertEquals("john.doe@example.com",
                     validator.identity(new Certificate[]{ builder.buildSelfSigned().certificate() }));
    }

    @Test
    public void rejectsNonMatchingPattern() throws Exception
    {
        X509CertificateValidator validator = new X509CertificateValidator(Map.of(
                "identity_source", "subject_dn",
                "identity_pattern", "CN=([^,]+),OU=other,OU=users"));

        try
        {
            validator.identity(new Certificate[]{ certificate("DC=COM,DC=Fabrikam,OU=Sales,CN=Jeff Smith") });
            fail("Expected certificate identity extraction to fail");
        }
        catch (AuthenticationException e)
        {
            assertEquals("identity_pattern did not match subject_dn", e.getMessage());
        }
    }

    private static X509Certificate certificate(String subject) throws Exception
    {
        return new CertificateBuilder().subject(subject).buildSelfSigned().certificate();
    }
}
