package app.sphbuttons.crp;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertThrows;

import org.junit.Test;

/** The stereo's connect/disconnect command for this phone's calls or music link. */
public class PhoneLinkTest {
    private static final String ADDR = "22:22:22:22:22:22";

    @Test
    public void callsAndMusicAreAskedForSeparately() {
        Frame calls = PhoneLink.command(ADDR, true), music = PhoneLink.command(ADDR, true, PhoneLink.MUSIC);
        assertEquals(0x22, calls.id);
        assertEquals(1, calls.u(19));
        assertEquals("calls only", 1, calls.u(20));
        assertEquals(1, music.u(19));
        assertEquals("music only", 2, music.u(20));
        assertEquals("address terminated", 0, music.data[18]);
    }

    @Test
    public void theMusicLinkIsNeverDisconnected() {
        assertThrows(IllegalArgumentException.class, () -> PhoneLink.command(ADDR, false, PhoneLink.MUSIC));
        assertThrows(IllegalArgumentException.class, () -> PhoneLink.command(ADDR, true, 0));
    }
}
