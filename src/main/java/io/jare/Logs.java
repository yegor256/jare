/*
 * SPDX-FileCopyrightText: Copyright (c) 2016-2026 Yegor Bugayenko
 * SPDX-License-Identifier: MIT
 */
package io.jare;

import com.jcabi.aspects.ScheduleWithFixedDelay;
import com.jcabi.log.Logger;
import com.jcabi.s3.Bucket;
import com.jcabi.s3.Ocket;
import io.jare.model.Base;
import io.jare.model.Domain;
import java.io.BufferedReader;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStreamReader;
import java.net.URI;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.LocalDate;
import java.util.HashMap;
import java.util.Iterator;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.TimeUnit;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.zip.GZIPInputStream;
import org.apache.commons.lang3.StringUtils;
import org.takes.misc.Href;

/**
 * Logs in S3.
 *
 * @since 0.7
 */
@ScheduleWithFixedDelay(delay = 1, unit = TimeUnit.MINUTES)
final class Logs implements Runnable {

    /**
     * Parser of one line.
     */
    private static final Pattern PTN = Pattern.compile(
        StringUtils.join(
            "(\\d{4}-\\d{2}-\\d{2})\t",
            "\\d{2}:\\d{2}:\\d{2}\t",
            "[A-Z0-9]+\t",
            "(\\d+)\t",
            "\\d+\\.\\d+\\.\\d+\\.\\d+\t",
            "GET\t",
            "[a-z0-9]+.cloudfront.net\t",
            "/\t",
            "\\d{3}\t",
            "[^\t]+\t",
            "[^\t]+\t",
            "([^\t]*)\t"
        )
    );

    /**
     * Validation pattern for target URLs.
     *
     * @link https://tools.ietf.org/html/rfc3986
     */
    private static final Pattern VALID = Pattern.compile(
        "[A-Za-z0-9-%._~:/\\?#@!\\$&'\\(\\)\\*\\+,;=`\\[\\]]+"
    );

    /**
     * Pattern for a percent escape in a CloudFront log field.
     *
     * @link https://docs.aws.amazon.com/AmazonCloudFront/latest/DeveloperGuide/standard-logging-legacy-s3.html#LogFileFormat
     */
    private static final Pattern ESCAPE = Pattern.compile("%([0-9A-Fa-f]{2})");

    /**
     * Printable characters that CloudFront URL-encodes in log fields,
     * besides ASCII codes 0-32 and 127 and higher.
     */
    private static final Set<Integer> LOGGED = Set.of(
        0x22, 0x25, 0x27, 0x3c, 0x3e, 0x5b, 0x5c, 0x5d,
        0x5e, 0x60, 0x7b, 0x7c, 0x7d, 0x7e
    );

    /**
     * Base.
     */
    private final transient Base base;

    /**
     * Bucket.
     */
    private final transient Bucket bucket;

    /**
     * Ctor.
     *
     * @param bse Base
     * @param bkt Bucket
     */
    Logs(final Base bse, final Bucket bkt) {
        this.base = bse;
        this.bucket = bkt;
    }

    @Override
    public void run() {
        try {
            final Iterator<String> ockets = this.bucket.list("").iterator();
            if (ockets.hasNext()) {
                final String name = ockets.next();
                final long bytes = this.process(name);
                this.bucket.remove(name);
                Logger.info(this, "ocket %s processed: %d bytes", name, bytes);
            }
        } catch (final IOException ex) {
            throw new IllegalStateException(ex);
        }
    }

    private long process(final String name) throws IOException {
        final Ocket ocket = this.bucket.ocket(name);
        final Path path = Files.createTempFile("jare", ".gz");
        ocket.read(Files.newOutputStream(path));
        final Map<String, Map<LocalDate, Long>> map = new HashMap<>(0);
        try (
            BufferedReader input = new BufferedReader(
                new InputStreamReader(
                    new GZIPInputStream(
                        Files.newInputStream(path)
                    ),
                    StandardCharsets.UTF_8
                )
            )
        ) {
            while (true) {
                final String line = input.readLine();
                if (line == null) {
                    break;
                }
                Logs.parse(map, line);
            }
        }
        long total = 0L;
        for (final Map.Entry<String, Map<LocalDate, Long>> entry : map.entrySet()) {
            for (final Map.Entry<LocalDate, Long> usg
                : entry.getValue().entrySet()) {
                final Iterator<Domain> domains =
                    this.base.domain(entry.getKey()).iterator();
                if (domains.hasNext()) {
                    domains.next().usage().add(
                        usg.getKey(),
                        usg.getValue()
                    );
                }
                total += usg.getValue();
            }
        }
        return total;
    }

    private static void parse(final Map<String, Map<LocalDate, Long>> map,
        final CharSequence line) {
        final Matcher matcher = Logs.PTN.matcher(line);
        if (matcher.find()) {
            Logs.credit(map, matcher, Logs.domain(matcher.group(3)));
        }
    }

    private static void credit(final Map<String, Map<LocalDate, Long>> map,
        final Matcher matcher, final String domain) {
        if (domain != null) {
            if (!map.containsKey(domain)) {
                map.put(domain, new HashMap<>(0));
            }
            final Map<LocalDate, Long> target = map.get(domain);
            final LocalDate date = LocalDate.parse(matcher.group(1));
            if (!target.containsKey(date)) {
                target.put(date, 0L);
            }
            target.put(
                date,
                target.get(date) + Long.parseLong(matcher.group(2))
            );
        }
    }

    private static String domain(final String query) {
        String host = null;
        final Iterator<String> params = new Href(
            String.format("?%s", Logs.decoded(query))
        ).param("u").iterator();
        if (params.hasNext()) {
            host = Logs.host(params.next().trim());
        }
        return host;
    }

    /**
     * Removes exactly the CloudFront log encoding layer: the characters
     * CloudFront URL-encodes in log fields are restored, while other
     * percent escapes stay for {@link Href} to decode, as the relay does.
     * Literal plus signs are preserved.
     *
     * @param query Field from a CloudFront log
     * @return Same field without the log encoding
     */
    private static String decoded(final String query) {
        final StringBuilder out = new StringBuilder(query.length());
        final Matcher matcher = Logs.ESCAPE.matcher(query);
        int copied = 0;
        while (matcher.find(copied)) {
            out.append(query, copied, matcher.start());
            final int code = Integer.parseInt(matcher.group(1), 16);
            copied = matcher.end();
            if (code >= 0x80) {
                copied = Logs.appendRun(out, matcher, copied, code);
            } else if (code <= 0x20 || code >= 0x7f
                || Logs.LOGGED.contains(code)) {
                out.append((char) code);
            } else {
                out.append(matcher.group());
            }
        }
        out.append(query, copied, query.length());
        return out.toString();
    }

    private static int appendRun(final StringBuilder out,
        final Matcher matcher, final int start, final int first) {
        final ByteArrayOutputStream bytes = new ByteArrayOutputStream();
        bytes.write(first);
        int end = start;
        while (matcher.find(end) && matcher.start() == end) {
            bytes.write(Integer.parseInt(matcher.group(1), 16));
            end = matcher.end();
        }
        out.append(new String(bytes.toByteArray(), StandardCharsets.UTF_8));
        return end;
    }

    private static String host(final String target) {
        String result = null;
        if (Logs.VALID.matcher(target).matches()) {
            try {
                result = Logs.parsed(URI.create(target));
            } catch (final IllegalArgumentException ex) {
                Logger.info(
                    Logs.class,
                    "target %s has a malformed escape, skipping it",
                    target
                );
            }
        }
        return result;
    }

    private static String parsed(final URI uri) {
        String result = null;
        if (uri.getHost() != null) {
            result = uri.getHost().toLowerCase(Locale.ENGLISH);
        }
        return result;
    }
}
