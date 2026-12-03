DESK BROWSER - how to get the APK (free, using GitHub)
1. Create a free account at github.com and make a new repository.
2. Unzip this project. Upload everything inside the DeskBrowser folder
   ("Add file" > "Upload files"), keeping the folders as they are.
3. Hidden folders are often skipped. If .github is missing: "Add file" >
   "Create new file", name it .github/workflows/build.yml and paste in build.yml.
4. Open the "Actions" tab, choose "Build APK", and wait for the green tick.
5. Open that run and download "DeskBrowser-apk". Unzip it and install app-debug.apk.
   Android will ask you to allow installs from unknown sources.
Alternative: open the folder in Android Studio and use Build > Build APK.
Needs Android 10 or newer.
