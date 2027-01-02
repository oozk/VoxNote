cd t; ls -d /Applications/Xcode*.app; X=$(ls -d /Applications/Xcode_26*.app /Applications/Xcode_27*.app 2>/dev/null | sort -V | tail -1); [ -n "$X" ] && export DEVELOPER_DIR="$X/Contents/Developer"; xcodebuild -version; sw_vers; iconutil -c icns VoxNote.iconset -o new.icns
mk() { A="/Applications/$1.app"; mkdir -p "$A/Contents/MacOS" "$A/Contents/Resources"; cp /bin/echo "$A/Contents/MacOS/x"; [ -n "$2" ] && cp "$2" "$A/Contents/Resources/VoxNote.icns"
plutil -create xml1 "$A/Contents/Info.plist"; for kv in CFBundleExecutable=x CFBundleIconFile=VoxNote.icns CFBundleIdentifier=t.$1 CFBundlePackageType=APPL CFBundleName=$1; do plutil -insert "${kv%%=*}" -string "${kv#*=}" "$A/Contents/Info.plist"; done; }
mk AOld old.icns; mk BNew new.icns; mk CGlass new.icns
xcrun actool VoxNote.icon --compile "/Applications/CGlass.app/Contents/Resources" --app-icon VoxNote --enable-on-demand-resources NO --platform macosx --minimum-deployment-target 12.0 --target-device mac --output-partial-info-plist p.plist --output-format human-readable-text
plutil -p p.plist; ls -la /Applications/CGlass.app/Contents/Resources
plutil -insert CFBundleIconName -string VoxNote /Applications/CGlass.app/Contents/Info.plist
for a in AOld BNew CGlass; do codesign -fs - /Applications/$a.app; /System/Library/Frameworks/CoreServices.framework/Frameworks/LaunchServices.framework/Support/lsregister -f /Applications/$a.app; done
sleep 3; DEVELOPER_DIR= swiftc render.swift -o render; ./render out.jpg /Applications/AOld.app /Applications/BNew.app /Applications/CGlass.app /System/Applications/Notes.app
sleep 1; echo "PNGBEGIN"; base64 -b 100 -i out.jpg; sleep 2; echo; echo "PNGEND"; sleep 6
