#!/bin/zsh
# Builds windows/build/Relay.exe and its installer on the Mac. Needs Go and NSIS (brew install go makensis).
set -e
cd "${0:A:h}"
VERSION=$(sed -nE 's/.*ShortVersionString<\/key><string>([0-9.]+).*/\1/p' ../mac/Info.plist)
cp ../guide/steps.txt ../guide/scenes.txt ui/
mkdir -p build
go run ./icon winres/relay.ico
go run github.com/tc-hib/go-winres@v0.3.3 make --in winres/winres.json --arch amd64 --out rsrc \
  --product-version $VERSION.0.0 --file-version $VERSION.0.0
GOOS=windows GOARCH=amd64 CGO_ENABLED=0 go build -trimpath -ldflags "-s -w -H windowsgui -X main.appVersion=$VERSION" -o build/Relay.exe .
makensis -V2 -DVERSION=$VERSION -DEXE=build/Relay.exe -DICON=winres/relay.ico "-DOUT=build/Relay for Windows.exe" installer.nsi
echo "Built windows/build/Relay for Windows.exe"
