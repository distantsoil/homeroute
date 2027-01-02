// Copyright 2026 distantsoil
// SPDX-License-Identifier: Apache-2.0
package ev.homeroute.sdk;

/** Host checks of the producer's single-output ownership policy. */
public final class LeaseTest {
    public static void main(String[] args) {
        OutputLease slot = new OutputLease();
        Object a = new Object(), b = new Object();
        assert !slot.claim(null, 1, 800, 480);
        assert !slot.claim(a, 0, 800, 480);
        assert !slot.claim(a, 1, 0, 480);
        assert !slot.claim(a, 1, 1921, 1080);
        assert !slot.claim(a, 1, 1920, 1081);
        assert slot.claim(a, 1, 1920, 1080);
        assert !slot.claim(b, 2, 480, 415);
        assert !slot.claim(a, 1, 480, 415);
        assert !slot.retire(b, 1);
        assert !slot.retire(a, 0);
        assert slot.retire(a, 1);
        assert slot.claim(b, 1, 480, 415);
        assert !slot.retire(a, 1);
        assert slot.retire(b, 1);
        assert !slot.retire(b, 1);
    }
}
