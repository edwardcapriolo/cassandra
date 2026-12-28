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
import java.security.cert.CertificateParsingException;
import java.security.cert.X509Certificate;
import java.util.ArrayList;
import java.util.Collection;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

import javax.naming.InvalidNameException;
import javax.naming.ldap.LdapName;
import javax.naming.ldap.Rdn;
import javax.security.auth.x500.X500Principal;

import org.apache.cassandra.exceptions.AuthenticationException;
import org.apache.cassandra.exceptions.ConfigurationException;

import static org.apache.cassandra.utils.LocalizeString.toLowerCaseLocalized;

/**
 * Extracts identities from common X.509 subject and SAN fields.
 *
 * <p>{@code identity_pattern}, when configured, is applied to the selected
 * source. The first capture group is returned; when there are no capture
 * groups, the complete match is returned.</p>
 */
public class X509CertificateValidator implements MutualTlsCertificateValidator
{
    private static final String IDENTITY_SOURCE = "identity_source";
    private static final String IDENTITY_PATTERN = "identity_pattern";
    private static final String DEFAULT_SOURCE = "subject_cn";
    private static final Set<String> SOURCES = Set.of("subject_dn", "subject_cn", "san_uri", "san_dns", "san_email");

    private final String identitySource;
    private final Pattern identityPattern;

    public X509CertificateValidator(Map<String, String> parameters)
    {
        Map<String, String> configured = parameters == null ? Map.of() : parameters;
        identitySource = toLowerCaseLocalized(configured.getOrDefault(IDENTITY_SOURCE, DEFAULT_SOURCE));
        validateSource(identitySource);

        String pattern = configured.get(IDENTITY_PATTERN);
        try
        {
            identityPattern = pattern == null ? null : Pattern.compile(pattern);
        }
        catch (RuntimeException e)
        {
            throw new ConfigurationException("Invalid identity_pattern: " + pattern, e);
        }
    }

    @Override
    public boolean isValidCertificate(Certificate[] clientCertificateChain)
    {
        return clientCertificateChain != null
               && clientCertificateChain.length > 0
               && clientCertificateChain[0] instanceof X509Certificate;
    }

    @Override
    public String identity(Certificate[] clientCertificateChain) throws AuthenticationException
    {
        if (!isValidCertificate(clientCertificateChain))
            throw new AuthenticationException("Client certificate is not an X.509 certificate");

        X509Certificate certificate = (X509Certificate) clientCertificateChain[0];
        List<String> values = sourceValues(certificate);
        if (identityPattern != null)
        {
            for (String value : values)
            {
                Matcher matcher = identityPattern.matcher(value);
                if (matcher.find())
                    return matcher.groupCount() == 0 ? matcher.group() : matcher.group(1);
            }
            throw new AuthenticationException("identity_pattern did not match " + identitySource);
        }

        if (values.isEmpty())
            throw new AuthenticationException("Unable to extract identity from " + identitySource);
        if (values.size() > 1)
            throw new AuthenticationException("Multiple identities found in " + identitySource);
        return values.get(0);
    }

    private List<String> sourceValues(X509Certificate certificate) throws AuthenticationException
    {
        switch (identitySource)
        {
            case "subject_dn":
                return List.of(certificate.getSubjectX500Principal().getName(X500Principal.RFC2253));
            case "subject_cn":
                return subjectAttribute(certificate, "CN");
            case "san_uri":
                return subjectAlternativeNames(certificate, 6);
            case "san_dns":
                return subjectAlternativeNames(certificate, 2);
            case "san_email":
                return subjectAlternativeNames(certificate, 1);
            default:
                throw new AuthenticationException("Unsupported identity_source: " + identitySource);
        }
    }

    private static List<String> subjectAttribute(X509Certificate certificate, String attribute) throws AuthenticationException
    {
        try
        {
            List<String> values = new ArrayList<>();
            for (Rdn rdn : new LdapName(certificate.getSubjectX500Principal().getName(X500Principal.RFC2253)).getRdns())
            {
                if (rdn.getType().equalsIgnoreCase(attribute))
                    values.add(String.valueOf(rdn.getValue()));
            }
            return values;
        }
        catch (InvalidNameException e)
        {
            throw new AuthenticationException("Invalid certificate subject DN", e);
        }
    }

    private static List<String> subjectAlternativeNames(X509Certificate certificate, int type) throws AuthenticationException
    {
        try
        {
            Collection<List<?>> names = certificate.getSubjectAlternativeNames();
            List<String> values = new ArrayList<>();
            if (names != null)
            {
                for (List<?> name : names)
                {
                    if (Integer.valueOf(type).equals(name.get(0)))
                        values.add(String.valueOf(name.get(1)));
                }
            }
            return values;
        }
        catch (CertificateParsingException e)
        {
            throw new AuthenticationException("Unable to parse certificate subject alternative names", e);
        }
    }

    private static void validateSource(String source)
    {
        if (!SOURCES.contains(source))
            throw new ConfigurationException("Unsupported identity_source: " + source);
    }

}
