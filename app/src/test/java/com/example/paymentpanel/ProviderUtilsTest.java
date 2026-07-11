package com.example.paymentpanel;

import org.junit.Test;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertTrue;

public class ProviderUtilsTest {

    @Test
    public void normalizesBothSupportedProviders() {
        assertEquals(ProviderUtils.BKASH, ProviderUtils.normalizeProvider(" bKash "));
        assertEquals(ProviderUtils.NAGAD, ProviderUtils.normalizeProvider("NAGAD"));
    }

    @Test
    public void supportsOnlyBkashAndNagad() {
        assertTrue(ProviderUtils.isSupported(ProviderUtils.BKASH));
        assertTrue(ProviderUtils.isSupported(ProviderUtils.NAGAD));
        assertFalse(ProviderUtils.isSupported("rocket"));
        assertFalse(ProviderUtils.isSupported(""));
    }

    @Test
    public void mapsProviderChannelCodesInBothDirections() {
        assertEquals("*247#", ProviderUtils.channelCodeFor(ProviderUtils.BKASH));
        assertEquals("*167#", ProviderUtils.channelCodeFor(ProviderUtils.NAGAD));
        assertEquals(ProviderUtils.BKASH, ProviderUtils.providerFromChannelCode("*247#"));
        assertEquals(ProviderUtils.NAGAD, ProviderUtils.providerFromChannelCode("*167#"));
        assertNull(ProviderUtils.channelCodeFor("rocket"));
    }

    @Test
    public void paymentProviderUsesNormalizedProvider() {
        assertEquals(PaymentProvider.BKASH,
                PaymentProvider.fromNormalized(ProviderUtils.BKASH));
        assertEquals(PaymentProvider.NAGAD,
                PaymentProvider.fromNormalized(ProviderUtils.NAGAD));
        assertNull(PaymentProvider.fromNormalized("rocket"));
    }
}
