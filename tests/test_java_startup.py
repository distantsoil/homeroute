"""Host decoder startup/ownership checks, not Android graphics or native decode proof.

Run with: python -m unittest -v tests.test_java_startup
Production first compiles unmodified against SDK30. A second host compile replaces
only JNI declarations and library-load calls with deterministic boundary doubles, never production logic.
No libraries are installed or executed.
"""
from pathlib import Path
import os
import subprocess
import tempfile
import unittest

from tests.test_lifecycle import ROOT, jdk_tool


class JavaStartupTests(unittest.TestCase):
    @classmethod
    def setUpClass(cls):
        sdk = os.environ.get('ANDROID_HOME') or os.environ.get('ANDROID_SDK_ROOT')
        if not sdk:
            local = os.environ.get('LOCALAPPDATA')
            if not local:
                raise RuntimeError('Set ANDROID_HOME to the installed Android SDK')
            sdk = str(Path(local) / 'Android/Sdk')
        android = Path(sdk) / 'platforms/android-30/android.jar'
        if not android.is_file():
            raise RuntimeError(f'Installed Android 30 SDK jar not found: {android}')
        cls.java = jdk_tool('java')
        javac = jdk_tool('javac')
        temporary = tempfile.TemporaryDirectory(prefix='homeroutes-startup-')
        cls.addClassCleanup(temporary.cleanup)
        work = Path(temporary.name)
        production, host = work / 'production', work / 'host'
        production.mkdir()
        host.mkdir()
        subprocess.run([javac, '--release', '8', '-classpath', str(android), '-d', str(production),
                        *map(str, sorted((ROOT / 'native/java').rglob('*.java')))],
                       check=True, timeout=30, cwd=work)
        startup = ROOT / 'tests/startup'
        fixtures = sorted(path for path in (ROOT / 'tests/host').rglob('*.java')
                          if not (startup / path.relative_to(ROOT / 'tests/host')).exists())
        fixtures += sorted(startup.rglob('*.java'))
        clock = work / 'SystemClock.java'
        clock.write_text('package android.os; public final class SystemClock { '
                         'public static long uptimeMillis() { return Handler.now; } }')
        fixtures.append(clock)
        replacements = {
            'Video': {
                'aaSlots[i]=new AaPacket();':
                    '{ if (DecoderFixture.rejectSpare && i>0) throw new OutOfMemoryError(); aaSlots[i]=new AaPacket(); }',
                'private static native boolean aaFocus(int ticket, boolean resume);':
                    'private static boolean aaFocus(int ticket, boolean resume) { return DecoderStartupTest.focus(ticket,resume); }',
                'private static native void aaRecovered(int ticket);':
                    'private static void aaRecovered(int ticket) { DecoderStartupTest.recovered(ticket); }',
                'private static native void aaConsumed(int ticket);':
                    'private static void aaConsumed(int ticket) { DecoderFixture.credits.add(ticket); }',
                'private static native long decoderCreate(Surface surface, int width, int height);':
                    'private static long decoderCreate(Surface surface, int width, int height) { return DecoderFixture.create(surface,width,height); }',
                'private static native long decoderCreateAa(Surface surface, int width, int height);':
                    'private static long decoderCreateAa(Surface surface, int width, int height) { return DecoderFixture.create(surface,width,height); }',
                'private static native int decoderDecode(long handle, ByteBuffer data, int size);':
                    'private static int decoderDecode(long handle, ByteBuffer data, int size) { return DecoderFixture.decode(handle,data,size); }',
                'private static native void decoderEndCalibration(long handle);':
                    'private static void decoderEndCalibration(long handle) { DecoderFixture.endCalibration(handle); }',
                'private static native void decoderDestroy(long handle);':
                    'private static void decoderDestroy(long handle) { DecoderFixture.destroy(handle); }',
            },
            'Bridge': {
                'System.load("/data/nemesis/apps/homeroute/files/libhomeroutes.so");':
                    'DecoderFixture.load("/data/nemesis/apps/homeroute/files/libhomeroutes.so");',
                'System.load("/data/nemesis/apps/homeroute/files/libhomeroutes_codec.so");':
                    'DecoderFixture.load("/data/nemesis/apps/homeroute/files/libhomeroutes_codec.so");',
                'private static native boolean initialize();':
                    'private static boolean initialize() { return DecoderFixture.initialize(); }',
                'private static native void ready();':
                    'private static void ready() { DecoderFixture.readyCalls++; }',
            },
        }
        for name, methods in replacements.items():
            source = (ROOT / f'native/java/ev/homeroutes/{name}.java').read_text()
            for declaration, double in methods.items():
                if source.count(declaration) != 1:
                    raise RuntimeError(f'Host JNI seam no longer matches {name}: {declaration}')
                source = source.replace(declaration, double)
            copy = work / f'{name}.java'
            copy.write_text(source)
            fixtures.append(copy)
        subprocess.run([javac, '--release', '8', '-classpath',
                        os.pathsep.join(map(str, (production, android))), '-d', str(host),
                        *map(str, fixtures), str(ROOT / 'tests/StartupTest.java'),
                        str(ROOT / 'tests/DecoderStartupTest.java'),
                        str(ROOT / 'tests/HomeSurfaceTest.java')],
                       check=True, timeout=30, cwd=work)
        cls.classpath = os.pathsep.join(map(str, (host, production, android)))

    def run_case(self, case):
        subprocess.run([self.java, '-ea', '-classpath', self.classpath,
                        'ev.homeroutes.StartupTest', case], check=True, timeout=10)

    def test_java_failure_retained_without_replacing_native_detail(self):
        self.run_case('failure')

    def test_denied_property_write_does_not_escape_failure_handler(self):
        self.run_case('denied')

    def test_native_load_failure_never_publishes_renderer(self):
        self.run_case('load')

    def test_constructor_queues_hardware_initialization(self):
        self.run_case('constructor')

    def test_boot_readiness_requires_verified_publication_and_graphics(self):
        for case in ('boot-before', 'boot-after', 'boot-retry-before', 'boot-retry-after',
                     'boot-retry-deferred', 'boot-wrong-binder'):
            with self.subTest(case=case):
                self.run_case(case)

    def test_publication_retry_preserves_failed_graphics_diagnostic(self):
        self.run_case('boot-failed-graphics')

    def test_missing_surface_service_retries_once_then_stays_disabled(self):
        self.run_case('boot-unavailable')

    def test_wired_and_wireless_use_saved_view_and_factory_protocol(self):
        self.run_case('aa-profiles')

    def test_android_auto_admission_disabled_transports_and_unknown_mode(self):
        self.run_case('aa-admission')

    def test_android_auto_source_can_select_auxiliary_mode_zero(self):
        self.run_case('aa-video-config')

    def decoder_case(self, case):
        subprocess.run([self.java, '-ea', '-classpath', self.classpath,
                        'ev.homeroutes.DecoderStartupTest', case], check=True, timeout=10)

    def test_android_auto_lost_keyframe_after_config(self):
        self.decoder_case('aa-new-config')

    def test_android_auto_recovery_timers(self):
        for case in ('aa-retry', 'aa-hidden', 'aa-replaced'):
            with self.subTest(case=case):
                self.decoder_case(case)

    def test_android_auto_partial_buffer_allocation(self):
        self.decoder_case('aa-memory')

    def test_allocation_failure_blocks_readiness_and_frame_retries(self):
        self.decoder_case('missing')

    def test_jni_failure_blocks_readiness(self):
        self.decoder_case('linkage')

    def test_probe_released_before_readiness(self):
        self.decoder_case('ready')

    def test_probe_release_failure_blocks_readiness(self):
        self.decoder_case('probe-release')

    def test_gl_failure_releases_probe_and_partial_graphics(self):
        self.decoder_case('graphics')

    def test_session_allocation_failure_releases_surfaces_and_stops_retries(self):
        self.decoder_case('allocation')

    def test_decode_failure_preserves_error_and_releases_resources(self):
        self.decoder_case('decode-error')

    def test_annex_b_ownership_reuse_and_synchronous_consumption(self):
        self.decoder_case('frames')

    def test_android_auto_annex_b_bounds_and_disconnect(self):
        self.decoder_case('aa')

    def test_live_receiver_grants_and_graphics_retirement(self):
        for case in ('live-cp', 'live-aa', 'live-factory', 'live-swap-race',
                     'live-swap-failure', 'live-retire-failure'):
            with self.subTest(case=case):
                self.decoder_case(case)

    def test_failed_factory_teardown_blocks_custom_output(self):
        for failure in ('detach', 'swap', 'context', 'release-exception'):
            with self.subTest(failure=failure):
                subprocess.run([self.java, '-ea', '-classpath', self.classpath,
                    'ev.homeroutes.DecoderStartupTest', 'live-factory-retire-failure', failure],
                    check=True, timeout=10)

    def test_capture_is_private_opt_in_bounded_and_does_not_overwrite(self):
        self.decoder_case('capture')

    def test_calibration_expiry_hides_only_a_stale_pattern(self):
        for case in ('calibration','calibration-live'):
            with self.subTest(case=case):
                self.decoder_case(case)

    def test_queued_or_stalled_frame_does_not_trap_transport_shutdown(self):
        for stage in ('queued','started'):
            with self.subTest(stage=stage):
                self.decoder_case('timeout-' + stage)

    def test_session_replaced_during_decode_cannot_present(self):
        self.decoder_case('session-race')

    def test_target_replaced_during_decode_cannot_receive_stale_visibility(self):
        self.decoder_case('target-race')

    def test_decoder_release_failure_does_not_leak_surfaces(self):
        self.decoder_case('release')

    def test_texture_latch_gl_error_hides_overlay_and_retains_stage(self):
        self.decoder_case('gl-latch')

    def test_draw_gl_error_never_reports_successful_output(self):
        self.decoder_case('gl-draw')

    def test_render_diagnostics_distinguish_stages_without_frame_spam(self):
        self.decoder_case('diagnostics')

    def test_window_loss_recovers_without_restarting_stream(self):
        for operation in ('create', 'bind', 'swap'):
            errors = ('0x300b', '0x300d')
            if operation == 'create':
                errors += ('0x3003',)
            for error in errors:
                with self.subTest(operation=operation, error=error):
                    subprocess.run([self.java, '-ea', '-classpath', self.classpath,
                        'ev.homeroutes.DecoderStartupTest', 'window', operation, error],
                        check=True, timeout=10)

    def test_reconnect_after_repeated_home_allocation_failure(self):
        self.decoder_case('allocation-reconnect')
        self.decoder_case('allocation-disconnect')

    def test_surface_replaced_during_failed_swap_recovers_cached_frame(self):
        subprocess.run([self.java, '-ea', '-classpath', self.classpath,
            'ev.homeroutes.DecoderStartupTest', 'window', 'swap', '0x300d', 'race'],
            check=True, timeout=10)

    def test_context_loss_reconstructs_only_on_later_session(self):
        for operation in ('create', 'bind', 'swap', 'pbuffer'):
            for recovery in ('success', 'failed', 'replace', 'detach', 'allocation'):
                with self.subTest(operation=operation, recovery=recovery):
                    subprocess.run([self.java, '-ea', '-classpath', self.classpath,
                        'ev.homeroutes.DecoderStartupTest', 'context', operation, recovery],
                        check=True, timeout=10)

    def test_fatal_graphics_errors_reconstruct_for_later_session(self):
        for operation in ('window', 'latch', 'draw', 'lost-latch', 'lost-draw', 'texture'):
            with self.subTest(operation=operation):
                subprocess.run([self.java, '-ea', '-classpath', self.classpath,
                    'ev.homeroutes.DecoderStartupTest', 'fatal-graphics', operation],
                    check=True, timeout=10)

    def test_partial_egl_initialization_preserves_shared_display(self):
        for operation in ('initialize', 'context', 'pbuffer', 'program'):
            with self.subTest(operation=operation):
                self.decoder_case('partial-' + operation)

    def test_decoder_dimensions_are_bounded_before_native_allocation(self):
        self.decoder_case('dimensions')

    def test_context_binding_failure_releases_replaced_and_detached_targets(self):
        self.decoder_case('target-bind')

    def test_context_loss_before_first_packet_fails_the_active_session(self):
        self.decoder_case('context-before-packet')

    def test_home_surface_retained_stages_and_stale_callback_guards(self):
        subprocess.run([self.java, '-ea', '-classpath', self.classpath,
                        'ev.homeroutes.HomeSurfaceTest'], check=True, timeout=10)


if __name__ == '__main__':
    unittest.main()
