export const REPO = "https://github.com/SarcasticSphinx/relay";
const latest = (file: string) => `${REPO}/releases/latest/download/${file}`;

export const DOWNLOADS = {
  android: { name: "Android", file: "Relay-for-Android.apk", url: latest("Relay-for-Android.apk"), size: "0.3 MB", needs: "Android 14 or later" },
  mac: { name: "Mac", file: "Relay-for-Mac.dmg", url: latest("Relay-for-Mac.dmg"), size: "1.9 MB", needs: "macOS 14 or later, Apple silicon or Intel" },
  windows: { name: "Windows", file: "Relay-for-Windows.exe", url: latest("Relay-for-Windows.exe"), size: "2.2 MB", needs: "Windows 10 or 11, 64-bit" },
};
export const GUIDE = latest("Relay-Guide.pdf"), SUMS = latest("SHA256SUMS.txt");

export const PAGES = [
  { href: "/download", name: "Download" },
  { href: "/setup", name: "Set up" },
  { href: "/help", name: "Help" },
  { href: "/news", name: "What’s new" },
  { href: "/security", name: "Security" },
  { href: "/privacy", name: "Privacy" },
];
