import type { NextConfig } from "next";

// Every page is made in advance, so any web server can host them. SITE_BASE is the folder they are in, such as /relay on GitHub Pages.
const config: NextConfig = {
  output: "export",
  basePath: process.env.SITE_BASE || "",
  trailingSlash: true,
  images: { unoptimized: true },
  devIndicators: false,
  turbopack: { root: import.meta.dirname },
};

export default config;
