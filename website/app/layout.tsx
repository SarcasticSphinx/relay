import type { Metadata, Viewport } from "next";
import localFont from "next/font/local";
import { Footer } from "@/components/footer";
import { Glide } from "@/components/glide";
import { Header } from "@/components/header";
import "./globals.css";

const font = localFont({ src: "./fonts/google-sans-flex.woff2", variable: "--font-google-sans", weight: "100 1000", display: "swap" });

export const metadata: Metadata = {
  metadataBase: new URL(process.env.SITE_URL || "http://localhost:3000"),
  title: { default: "Relay: Phone & Laptop, Fused", template: "%s – Relay" },
  description: "Relay makes an Android phone and a Mac or Windows PC work as one: files, clipboard, login codes, a lost phone that rings, and a ring around the camera that shows what matters now.",
  openGraph: { siteName: "Relay", type: "website", images: ["/social.png"] },
  twitter: { card: "summary_large_image" },
};
export const viewport: Viewport = { themeColor: [{ media: "(prefers-color-scheme: light)", color: "#f2f5fb" }, { media: "(prefers-color-scheme: dark)", color: "#12151d" }] };

export default function Layout({ children }: { children: React.ReactNode }) {
  return (
    <html lang="en" className={font.variable} data-scroll-behavior="smooth">
      <body>
        <a href="#main" className="fixed left-4 top-4 z-[60] -translate-y-24 rounded-full bg-ink px-5 py-2.5 text-paper focus:translate-y-0">Skip to the content</a>
        <Glide />
        <Header />
        <main id="main">{children}</main>
        <Footer />
      </body>
    </html>
  );
}
