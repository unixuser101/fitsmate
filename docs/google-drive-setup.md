# Google Drive setup (one time, about 10 minutes)

FitsMate uploads to Google Drive with Google's own sign-in. Google needs to know the app exists, so
the app's owner registers it once. People who use the app only tap "Sign in with Google".

FitsMate asks for the `drive.file` permission only: it can see and change the files it uploads
(in `My Drive/FitsMate`) and nothing else in your Drive.

1. Open [Google Cloud Console](https://console.cloud.google.com/) and sign in with your Google
   account. Create a project (top bar, project picker, **New project**), name it `FitsMate`.
2. Go to **APIs & Services → Library**, search **Google Drive API**, and click **Enable**.
3. Go to **Google Auth Platform** (also called **OAuth consent screen**) and click **Get started**.
   - App name: `FitsMate`. User support email: your email.
   - Audience: **External**.
   - Contact email: your email. Accept the policy and click **Create**.
4. In **Audience → Test users**, click **Add users** and add the Gmail address you use on your phone.
5. In **Data access**, click **Add or remove scopes**, tick `.../auth/drive.file`
   (search "drive.file"), click **Update**, then **Save**.
6. In **Clients**, click **Create client**:
   - Application type: **Android**
   - Package name: `app.fitsmate`
   - SHA-1 certificate fingerprint: `2F:55:AF:E4:69:98:36:BC:29:E8:5B:EE:88:1C:D8:23:77:F4:68:5F`
   - Click **Create**. There is nothing to copy back into the app.

Changes can take a few minutes to reach Google's servers. Then in FitsMate, select folders and tap
**Google Drive**.

## Sharing the app with others

While the project is in **Testing**, only test users (up to 100) can sign in. To let anyone sign in,
click **Publish app** under Audience. `drive.file` is not a sensitive scope, so Google does not run
a security review, but it may ask for a privacy policy link and a short brand verification.

If FitsMate is ever published on the Play Store, add a second Android client with the Play app
signing key's SHA-1 (Play Console → App integrity).
