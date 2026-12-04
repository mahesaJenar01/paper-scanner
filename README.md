# Paper Scanner

Paper Scanner is a native Android app for turning paper documents and photos into multipage PDFs. Page processing runs on the device. Android 9 or later is required.

1. Tap **Scan paper** to take a photo, or **Import photos** to select existing images.
2. Drag the four corners to the edges of the paper. You can rotate the page or switch it to grayscale. Tap **Apply** when it looks right.
3. Add more pages. Tap a page to edit it, move it up or down, or remove it.
4. Tap **Save PDF** and choose a name and location. Tap **Share PDF** to send the saved file.

The current draft is kept on the device. PDFs are saved to the location you choose.

## Install and update with Obtainium

1. Push this project to a GitHub repository.
2. Run `run.bat release` and upload the resulting APK as a GitHub Release asset.
3. In Obtainium, add the URL of the GitHub repository and install the release.
4. Publish future versions with the same application ID and signing key, a larger `versionCode`, and a new release tag.

Install each update over the existing app. Uninstalling can delete the local draft and other app data. See [BUILDING.md](BUILDING.md) for debug builds, signing setup, and the exact publishing command.
