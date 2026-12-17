# Windows MSI signing

Use [RoosterTV Windows MSI](https://github.com/FutureLine67/RoosterTV-Desktop/actions/workflows/test-build.yml)
on `main` with **unsigned_test_only** unchecked. The default run requires signing.
The workflow signs the renamed MSI after Gradle finishes, verifies the embedded
signature, publisher, trust and timestamp, then uploads **roostertv-windows-alpha.msi**
directly. Test that exact file and compare its SHA-256 with the signing job summary
before attaching it unchanged to a GitHub release. Publishing remains manual.

The one-day `INTERNAL-unsigned-signing-input` artifact is job transport only.
Upstream candidates, non-main runs and explicit unsigned tests produce only
`RoosterTV-Windows-UNSIGNED-test-only`. Never distribute these artifacts.
Only the separate signing job on main can request an Azure token.
Protect changes to workflows and main. The Azure trust is scoped to the branch.

## One-time setup

1. In [Microsoft Artifact Signing](https://learn.microsoft.com/azure/artifact-signing/quickstart),
   create the signing account, complete identity validation and create a **Public Trust**
   certificate profile. The test and private profiles are unsuitable for public downloads.
2. Create a dedicated Entra application and service principal. Assign **Artifact Signing
   Certificate Profile Signer** at the certificate profile scope only. Use
   [OIDC federation](https://github.com/Azure/artifact-signing-action/blob/v2.0.0/docs/OIDC.md).
   No client secret, PFX or private key goes in GitHub.
3. Create a federated credential using the exact values below. Select **Other issuer**
   if the portal's GitHub template omits the immutable IDs.

   | Field | Value |
   | --- | --- |
   | Issuer | `https://token.actions.githubusercontent.com` |
   | Audience | `api://AzureADTokenExchange` |
   | Subject | `repo:FutureLine67@260323112/RoosterTV-Desktop@1490960732:ref:refs/heads/main` |

   If the repository moves or its OIDC settings change, verify the subject prefix
   at `GET /repos/FutureLine67/RoosterTV-Desktop/actions/oidc/customization/sub`.

4. Set [Actions repository variables](https://github.com/FutureLine67/RoosterTV-Desktop/settings/variables/actions).

   | Variable | Value |
   | --- | --- |
   | `AZURE_CLIENT_ID` | Application (client) ID |
   | `AZURE_TENANT_ID` | Directory (tenant) ID |
   | `AZURE_SUBSCRIPTION_ID` | Signing account subscription ID |
   | `SIGNING_ENDPOINT` | Regional endpoint shown on the signing account |
   | `SIGNING_ACCOUNT` | Signing account name |
   | `SIGNING_PROFILE` | Public Trust certificate profile name |
   | `SIGNING_PUBLISHER` | Exact certificate subject common name (CN), including case |

5. Run the workflow from main. In PowerShell 7 with the Windows SDK installed,
   verify the downloaded file again with the expected publisher.

   ```powershell
   ./.rooster-ci/verify-windows-msi.ps1 -Path "$HOME/Downloads/roostertv-windows-alpha.msi" -Publisher "Exact publisher CN"
   ```

A failed signing run cannot produce a verified release artifact. Check the missing
variable list, federated subject, signer role, endpoint and publisher before retrying.
Signing does not retroactively update previous releases or guarantee SmartScreen reputation.
