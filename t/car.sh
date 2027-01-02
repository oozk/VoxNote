cd t; mkdir car; export DEVELOPER_DIR=$(ls -d /Applications/Xcode_26*.app | sort -V | tail -1)/Contents/Developer
xcrun actool VoxNote.icon --compile car --app-icon VoxNote --enable-on-demand-resources NO --platform macosx --minimum-deployment-target 12.0 --target-device mac --output-partial-info-plist p.plist --output-format human-readable-text
plutil -p p.plist; ls -la car
