"""Makes the manifest of Relay for Google Play from the usual one: python3 play.py AndroidManifest.xml result.xml (see Edition.java)."""
import sys
import xml.etree.ElementTree as ET

A = "{http://schemas.android.com/apk/res/android}"
P = "android.permission."
ET.register_namespace("android", A[1:-1])
root = ET.parse(sys.argv[1]).getroot()
app = root.find("application")


def one(elements, name):
    found = [e for e in elements if e.get(A + "name") == name]
    assert len(found) == 1, f"{name} is {len(found)} times in the manifest"
    return found[0]


for name in ["RECEIVE_SMS", "READ_EXTERNAL_STORAGE", "BLUETOOTH", "BLUETOOTH_ADMIN"]:
    root.remove(one(root.findall("uses-permission"), P + name))
# Later versions don't tie a network of the phone's own to the location.
for name in ["ACCESS_COARSE_LOCATION", "ACCESS_FINE_LOCATION"]:
    one(root.findall("uses-permission"), P + name).set(A + "maxSdkVersion", "32")
for name, more in {
    "BLUETOOTH_SCAN": {"usesPermissionFlags": "neverForLocation"},
    "NEARBY_WIFI_DEVICES": {"usesPermissionFlags": "neverForLocation"},
    "FOREGROUND_SERVICE_CONNECTED_DEVICE": {},
}.items():
    e = ET.Element("uses-permission", {A + "name": P + name, **{A + k: v for k, v in more.items()}})
    root.insert(1, e)
root.find("uses-sdk").set(A + "targetSdkVersion", "36")
app.set(A + "enableOnBackInvokedCallback", "true")
one(app.findall("service"), ".ClipService").set(A + "foregroundServiceType", "connectedDevice")
ET.ElementTree(root).write(sys.argv[2], encoding="utf-8", xml_declaration=True)
