# Releasing HomeRoute 1.2.3

**After 1.2.3:** the published installer is still Apache-2.0. For the first AGPL-3.0-only release, use a new version and a full rebuild. Do not reuse the 1.2.3 installer or the four-file substitution below. Check `files/HomeRoute-source.zip` against the tagged inputs, including the build scripts, and keep the FFmpeg source and relink kit. Identify the source archive in both the store description and GitHub release notes. Check the SDK ZIP, JAR and both APKs separately for the Apache-2.0 licence and SDK notice.

The Android Auto receiver changed. A Java-only refresh would leave the old native receiver installed. Build the installer locally with the reviewed firmware inputs. [GitHub Actions](https://github.com/distantsoil/homeroute/actions/workflows/release.yml) verifies that exact installer, builds the launcher SDK and checks Windows extraction. Do not upload firmware or raw captures to GitHub.

| File | Where it goes |
| --- | --- |
| `homeroute-1.2.3.zip` | Attach to the GitHub draft and upload the same intact file to the NEMESIS Store after publication. |
| `homeroute-sdk-1.2.3.zip` | GitHub Releases only. Keep both sample apps from the same build together. |
| `SHA256SUMS.txt` | GitHub Releases. Verify both downloads with this file. |

## Check a build before tagging

1. Run the [full build](../README.md#local-build) and check stock and base-stack Porter replay. For 1.2.3 retain the verified 1.2.2 archive layout and unchanged payloads. Replace only `NEMESIS.data`, `files/libhomeroute_aa.so` and the `HKMC_DiPO` and `HKMC_GPM` deltas in `files/porter/delta/`. Both apps carry the updated video classes. Check that their OEM hooks and fingerprint inputs are unchanged. Preserve the codec notices and source/relink archive.
2. Check the outer and nested ZIPs, both native patch families and both reviewed Android Auto receiver replays using the final packaged library. Compare the metadata with the release source. Review the installer SHA-256 independently and pin it in the [release script](../tools/release.sh) alongside the version. Update the [workflow](../.github/workflows/release.yml) and [release tests](../tests/test_release.py) together.
3. Create a **draft** release for `v1.2.3` targeting `stable`, without creating the tag yet. Attach only the reviewed installer. Never replace an existing asset. Under **Actions → HomeRoute release → Run workflow**, select the reviewed branch. A manual run tests and builds only.
4. Download **release-files**. Extract only the outer Actions archive. Run `sha256sum -c SHA256SUMS.txt` or compare `Get-FileHash -Algorithm SHA256 *.zip` in PowerShell. Compare the installer byte-for-byte with the reviewed ZIP. SDK hashes can differ between builds because the example apps use a new development certificate each time. Record the exact build and outstanding [vehicle checks](ccnc-maphost.md#parked-acceptance-checks) separately.

## Publish the reviewed build

1. After approval, merge into `stable` and confirm the installer checks passed. Create the signed tag with `git tag -s v1.2.3` on the reviewed merge, including the installer SHA-256 in the tag message. Run `git verify-tag v1.2.3`, then push only that tag. GitHub should show it as **Verified**. Never move a published tag.
2. Watch **Actions → HomeRoute release**. A tag push repeats verification, certifies both ZIPs, adds the SDK and checksums to the installer-only draft, and downloads all three assets to compare their bytes. If the draft is missing, published or contains unexpected files, stop and inspect it.
3. Verify the target, notes, known limitations and all three files in the draft. With publication approved, choose **Publish release**. Check the public downloads and their hashes, then run `gh attestation verify homeroute-1.2.3.zip -R distantsoil/homeroute`. This proves the ZIP passed our release workflow. It does not mean GitHub compiled the installer, which is built locally. GitHub’s automatic source archives cannot be installed.
4. Submit only the verified installer ZIP to the NEMESIS Store. Store approval and GitHub publication are separate steps.
