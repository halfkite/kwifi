package com.halfkite.kwifi;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

import com.halfkite.kwifi.core.DeviceIdentifier;
import org.junit.Test;

public class DeviceIdentifierTest {
    @Test
    public void cleanHostnameStripsLocalSuffixesAndInvalid() {
        assertEquals("MyPhone", DeviceIdentifier.cleanHostname("MyPhone.local."));
        assertEquals("ThinkPad-X1", DeviceIdentifier.cleanHostname("ThinkPad-X1.mshome.net"));
        assertEquals("", DeviceIdentifier.cleanHostname("192.168.43.12"));
        assertEquals("", DeviceIdentifier.cleanHostname("localhost"));
        assertEquals("", DeviceIdentifier.cleanHostname("*"));
    }

    @Test
    public void randomMacDetectionAndOuiLookup() {
        assertTrue(DeviceIdentifier.isRandomMac("96:73:dc:2f:10:75"));
        assertTrue(DeviceIdentifier.isRandomMac("a2:11:22:33:44:55"));
        assertFalse(DeviceIdentifier.isRandomMac("fc:43:45:ab:79:48"));
        assertEquals("小米/红米设备", DeviceIdentifier.lookupOuiBrand("fc:43:45:ab:79:48"));
        assertEquals("", DeviceIdentifier.lookupOuiBrand("96:73:dc:2f:10:75"));
    }

    @Test
    public void identifyPrettifiesModelsAndTypes() {
        DeviceIdentifier.Identification iphone = DeviceIdentifier.identify(
                "00:1e:c2:11:22:33", "iPhone-15-Pro.local", "");
        assertEquals("iPhone 15 Pro", iphone.displayName);
        assertEquals("手机", iphone.kind);
        assertEquals("phone", iphone.icon);

        DeviceIdentifier.Identification ipad = DeviceIdentifier.identify(
                "3c:15:c2:11:22:33", "iPad-Air", "客厅平板");
        assertEquals("客厅平板", ipad.displayName);
        assertEquals("平板", ipad.kind);
        assertEquals("tablet", ipad.icon);

        DeviceIdentifier.Identification laptop = DeviceIdentifier.identify(
                "54:ee:75:11:22:33", "ThinkPad-T14", "");
        assertEquals("ThinkPad T14", laptop.displayName);
        assertEquals("电脑", laptop.kind);
        assertEquals("laptop", laptop.icon);
    }
}
