# Releasing HomeRoute 1.2.2

One [GitHub Actions workflow](https://github.com/distantsoil/homeroute/actions/workflows/release.yml) builds the NEMESIS installer and the developer kit. You do not need to configure the launcher SDK to publish a release.

| File | Where it goes |
| --- | --- |
| `homeroute-1.2.2.zip` | Attach to GitHub Releases and upload the same intact file to the NEMESIS Store. |
| `homeroute-sdk-1.2.2.zip` | Attach to GitHub Releases for launcher developers. Keep both sample apps from the same build together. |
| `SHA256SUMS.txt` | Attach to GitHub Releases so users can verify either download. |

## Check a build before tagging

1. Review the [workflow](../.github/workflows/release.yml), [release script](../tools/release.sh), [Java builder](../tools/rebuild_java.py) and [release tests](../tests/test_release.py) alongside the package version. These checks admit only the reviewed version. For a new version, update the pins through review after independently establishing the expected installer digest. Native or OEM hook changes require the [full build](../README.md#local-build).
2. Go to **Actions → HomeRoute release → Run workflow**. Select the reviewed branch and run it. A manual run builds and tests only. Open the completed run and download **release-files** under **Artifacts**. Extract this outer Actions archive once. Leave the two ZIPs inside intact.
3. From that directory, run `sha256sum -c SHA256SUMS.txt` or compare `Get-FileHash -Algorithm SHA256 *.zip` in PowerShell with the checksums. Compare the installer with the independently reviewed build. SDK hashes can differ between builds because the demo apps use a new development certificate each time.

The job rebuilds 1.2.1 from the public 1.2.0 installer and the pinned 1.2.1 source before building 1.2.2. Each step verifies its input. The final installer must match the reviewed SHA-256. Windows also extracts both ZIPs. These checks do not establish compatibility with a particular vehicle. Record which exact build was tested and any remaining [vehicle checks](ccnc-maphost.md#parked-acceptance-checks).

## Publish the reviewed build

1. After approval, merge into `stable` and confirm the installer checks passed. Create the annotated tag `v1.2.2` on the reviewed merge, including the installer SHA-256 in the tag message. Push only that tag. Never move a published tag.
2. Watch **Actions → HomeRoute release**. A tag push runs the build and Windows checks, then creates or fills an empty draft under [Releases](https://github.com/distantsoil/homeroute/releases). The upload job downloads the three files again and compares every byte. If it finds a published release, duplicate drafts or existing assets, it stops. Inspect the existing release before retrying.
3. Verify the target, notes, known limitations and all three files in the draft. With publication approved, choose **Publish release**. Check the public downloads and their hashes. GitHub's automatic source archives cannot be installed.
4. Submit only the verified installer ZIP to the NEMESIS Store. Store approval and GitHub publication are separate steps.
