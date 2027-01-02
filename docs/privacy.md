# Privacy, network and permissions

What unstrap sends, what it asks Android for, and why. Your health data never leaves the phone, except for workouts you send to Strava.

## Network use

unstrap goes online for your Zepp account, for firmware, for workout maps and for Strava only when you ask it to, and once a day to look for a new version of itself, which you can turn off. It uploads no health data but the workouts you send to Strava.

- **Sign in with Zepp** opens Zepp's own sign-in page (watchface.zepp.com) in an in-app browser. unstrap never sees your password. After sign-in it reads the app token and user ID from the page's cookies. It then makes one request to Zepp's device list (`GET users/{userId}/devices` on `api-mifit*.zepp.com`) and shows you the strap's Bluetooth address and auth key to confirm. It saves the token and user ID for firmware checks and clears the Zepp cookies.
- **Check for update** sends your Zepp token, user ID, and the strap's firmware version, hardware version and serial number to the update server you set. **Download** fetches the image from the URL that server returns.
- **Workout maps** load map tiles from [OpenFreeMap](https://openfreemap.org) (`tiles.openfreemap.org`), only when you open the map of a GPS workout. No account, API key or cookies. Like any tile server it sees roughly where the map is and your IP address. **Route only** on the map page loads no tiles at all. Your route itself never leaves the phone unless you export it or send the workout to Strava.
- **Roads** on a workout's route map draws the route along the streets it took. For that, unstrap downloads the same OpenFreeMap tiles at street level for the area the route covers, keeps them on the phone for 30 days, and matches the route to their roads on the phone. The server sees the same as for the map, never the route. Choose **GPS** on the route map and none are fetched.
- **GPX** on a GPS workout's route map hands a GPX file of the route to the app you pick in the share sheet. unstrap itself sends nothing.

- **Strava** is off until you connect it on **You → Strava**. Strava wants a secret from every app that signs in, which an open source app can't hold, so you make an app of your own on Strava's website and bring its Client ID and Client Secret. Connecting opens Strava's page in a tab of your browser over unstrap, or in Strava's app (`www.strava.com/oauth`), where you allow uploads and nothing else. unstrap then sends the two keys and the code Strava gave it, to Strava only, and keeps the keys and the access it gets encrypted on this phone, out of every backup. **Disconnect** deletes them and tells Strava to end the access. A workout goes when you use **Send to Strava** in the menu of its page, or by itself once you turn that on under **Send automatically** on the Strava page. There is a switch for the workouts you record and one for those the strap finds. Both are off until you turn them on, and **Disconnect** turns them off again. They send only workouts that end after you turned them on, each 15 minutes after its end or your last change to it at the earliest, and turning a switch off stops those still waiting. What goes is its times, sport, name, heart rate, distance, energy, sets and, where you kept the route, the route. Strava then shows it to whoever your Strava settings say. Deleting it in unstrap leaves it on Strava.
- **New versions of unstrap.** Once a day, when the phone has a network, unstrap reads the list of its releases from GitHub (`GET api.github.com/repos/sayed0am/unstrap/releases`), and again when you tap **Check now**. The request carries no account, token or ID, only unstrap's version in the user agent. Like any server, GitHub sees your IP address. When a newer release is out, a notification says so once. Turn it off with **Check every day** in **You → Updates**.
- **Installing an update** downloads that release's APK from GitHub, only when you tap it. unstrap checks it against the SHA-256 GitHub lists for it, and that it's unstrap signed with the same key, before handing it to Android to install.

You can skip the sign-in and paste the key and token by hand instead.

## Permissions

- **Nearby devices (Bluetooth)** to find and connect to the strap.
- **Location** only if you turn on GPS for an outdoor workout, and only while that workout records. Never in the background otherwise. The route is used for distance, pace and the map, then discarded unless you choose **Keep route on this phone**. Without location, distance comes from the strap's steps (shown with ≈).
- **Notifications** for the "Helio Strap" connection notification, health alerts, the off-body reminder and new versions of unstrap.
- **Health Connect** read and write, only if you export to or restore from it, or turn on **Use weight from Health Connect**.
  - **Writing weight** is asked for with the other optional kinds. unstrap writes only the weights you typed, and takes one out again when you delete it here. A weight it read from another app is never written.
  - **Reading weight** is asked for only by **Use weight from Health Connect** on **You → Health Connect**, which is off until you switch it on. unstrap then reads the last 30 days of weights any app wrote there, when you open unstrap and at most every 15 minutes, never in the background. They stay on this phone. Turning it off, or taking the permission back, keeps the ones already read.
- **Phone state and notification access** only if you turn on phone alerts (see [Phone access](#phone-access)).
- **Wake lock** to keep the phone awake while a background sync runs (at most 10 minutes at a time), while a workout records (at most 12 hours) and while the strap's firmware is updated (at most 30 minutes).
- **Alarms and reminders** to buzz before bed and to change a widget on time. unstrap doesn't ask for it. Without it they come a few minutes late.
- **Run at startup** only to set the bedtime buzz's alarm again after the phone restarts.
- **Internet** only for the Zepp sign-in, firmware, workout maps, Strava and unstrap updates (see [Network use](#network-use)).
- **Install unknown apps** only to install an unstrap update you tapped. Android asks you to allow it the first time.
- **Keep strap connected in the background.** At the end of pairing, or from that row on the strap page, unstrap asks Android to link the strap to it as a companion device. Android shows its own prompt for that strap. It's a plain link, not Android's watch profile, so unstrap doesn't get access to calls, contacts or calendar. Once it's linked, Android leaves unstrap out of battery optimization and lets it reconnect from the background. On Android 12 and newer, Android also wakes unstrap when the strap comes into range, so it reconnects after the app is stopped or the phone restarts, without opening the app. Forget this strap removes the link. On phones without companion device support, or if you turn the prompt down, the row asks to turn off battery optimization for unstrap instead.

## Phone access

Both are off until you switch them on in **You → Alarms & alerts → Phone alerts**.

- **Incoming calls** needs the phone-state permission. unstrap uses it only to know when a call is ringing, answered or over. It never reads numbers, contacts or the call log. During Do Not Disturb the strap buzzes only if Do Not Disturb lets calls from anyone through. Calls let through only as starred contacts or repeat callers ring the phone but not the strap, because telling them apart would need the caller's number.
- **Notifications** needs notification access. unstrap looks only at which app a notification is from, whether it would make a sound (Do Not Disturb and silent apps are followed) and its category. It never reads the title or text, keeps no record of notifications, and sends the strap only a buzz. It asks Android only for notifications that alert, plus conversations. You can narrow that further, or leave out apps, on the notification-access page.
- **Apps**, under Notifications, is where you choose how each app buzzes. To let you pick one, unstrap reads the names and icons of the apps on your home screen while that page is open, on the phone only. It keeps the apps you add and how each one buzzes, in its settings and in the backups you make.

## Backup and restore

- **You → Export CSV** saves a zip with one CSV per table. **Import CSV** restores it on this phone or a new one. Data the strap synced always wins. The backup only fills in the days before the phone's earliest record. Import after the strap's first sync on a new phone. A failed import changes nothing.
- **Restore from Health Connect** brings back what unstrap wrote there, even after unstrap was uninstalled. Like the CSV import, it only fills gaps. Weights are the exception: Restore leaves them out, and **Use weight from Health Connect** brings back the ones you typed in the last 30 days.
