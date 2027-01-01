/*
 * SPDX-FileCopyrightText: Copyright (c) 2016-2026 Yegor Bugayenko
 * SPDX-License-Identifier: MIT
 */
package io.jare.dynamo;

import com.amazonaws.services.dynamodbv2.model.AttributeValue;
import com.amazonaws.services.dynamodbv2.model.AttributeValueUpdate;
import com.jcabi.dynamo.Attributes;
import com.jcabi.dynamo.Item;
import com.jcabi.dynamo.Region;
import com.jcabi.dynamo.Table;
import com.jcabi.dynamo.mock.H2Data;
import com.jcabi.dynamo.mock.MkRegion;
import io.jare.model.Usage;
import java.time.LocalDate;
import java.time.ZoneOffset;
import java.time.format.DateTimeFormatter;
import org.hamcrest.MatcherAssert;
import org.hamcrest.Matchers;
import org.junit.jupiter.api.Test;
import org.mockito.Mockito;

/**
 * Test case for {@link DyUsage}.
 *
 * @since 0.7
 */
final class DyUsageTest {

    /**
     * DyUsage can be record usage.
     *
     * @throws Exception If some problem inside
     */
    @Test
    void recordsUsage() throws Exception {
        final Usage usage = new DyUsage(DyUsageTest.item());
        usage.add(LocalDate.now(ZoneOffset.UTC), 1L);
        usage.add(LocalDate.now(ZoneOffset.UTC), 1L);
        MatcherAssert.assertThat(usage.total(), Matchers.equalTo(2L));
    }

    /**
     * DyUsage can be ignore old data.
     *
     * @throws Exception If some problem inside
     */
    @Test
    void ignoresOldData() throws Exception {
        final Usage usage = new DyUsage(DyUsageTest.item());
        usage.add(LocalDate.now(ZoneOffset.UTC), 1L);
        usage.add(LocalDate.now(ZoneOffset.UTC).minusDays(50), 1L);
        MatcherAssert.assertThat(usage.total(), Matchers.equalTo(1L));
    }

    /**
     * DyUsage can be print history.
     *
     * @throws Exception If some problem inside
     */
    @Test
    void printsHistory() throws Exception {
        final Usage usage = new DyUsage(DyUsageTest.item());
        usage.add(LocalDate.now(ZoneOffset.UTC), 1L);
        usage.add(LocalDate.now(ZoneOffset.UTC), 1L);
        MatcherAssert.assertThat(
            usage.history(),
            Matchers.hasEntry(
                Matchers.any(LocalDate.class),
                Matchers.equalTo(2L)
            )
        );
    }

    /**
     * DyUsage can be age out expired traffic for idle domains.
     *
     * @throws Exception If some problem inside
     */
    @Test
    void agesOutExpiredTrafficForIdleDomains() throws Exception {
        MatcherAssert.assertThat(
            new DyUsage(
                DyUsageTest.item(
                    DyUsageTest.xml(
                        DateTimeFormatter.BASIC_ISO_DATE.format(
                            LocalDate.now(ZoneOffset.UTC).minusDays(31)
                        ),
                        DateTimeFormatter.BASIC_ISO_DATE.format(
                            LocalDate.now(ZoneOffset.UTC)
                        )
                    ),
                    "1048577"
                )
            ).total(),
            Matchers.equalTo(1L)
        );
    }

    /**
     * DyUsage can be read total without usage attribute.
     *
     * @throws Exception If some problem inside
     */
    @Test
    void readsTotalWithoutUsageAttribute() throws Exception {
        final Item item = Mockito.mock(Item.class);
        Mockito.doReturn(false).when(item).has("usage");
        Mockito.doReturn(new AttributeValue("<usage/>")).when(item).get("usage");
        MatcherAssert.assertThat(
            new DyUsage(item).total(),
            Matchers.equalTo(0L)
        );
        Mockito.verify(item, Mockito.never())
            .put(Mockito.anyString(), Mockito.any(AttributeValueUpdate.class));
    }

    private static String xml(final String expired, final String fresh) {
        return String.format(
            "<usage><day id='%s'>1048576</day><day id='%s'>1</day></usage>",
            expired, fresh
        );
    }

    private static Item item() throws Exception {
        return DyUsageTest.item("<usage/>", "0");
    }

    private static Item item(
        final String usage,
        final String total
    ) throws Exception {
        final Region region = new MkRegion(
            new H2Data().with(
                "domains",
                new String[] {"domain"},
                "owner", "usage", "total"
            )
        );
        final Table table = region.table("domains");
        table.put(
            new Attributes()
                .with("domain", "yegor256.com")
                .with("owner", new AttributeValue("yegor256"))
                .with("usage", new AttributeValue(usage))
                .with("total", new AttributeValue().withN(total))
        );
        return table.frame()
            .where("domain", "yegor256.com")
            .iterator().next();
    }
}
