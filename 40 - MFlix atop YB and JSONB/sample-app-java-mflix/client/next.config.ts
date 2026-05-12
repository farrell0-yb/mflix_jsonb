import type { NextConfig } from "next";

const apiUrl = process.env.API_URL || "http://localhost:5034";

const nextConfig: NextConfig = {
  images: {
    // Bypass Next.js image optimization for remote poster URLs.
    // The posters are already optimized JPEGs on Amazon's CDN;
    // proxying them through Next.js causes intermittent timeouts
    // when many cards load at once.
    unoptimized: true,
  },
  // Enable compression for better performance
  compress: true,
  async rewrites() {
    return [
      {
        source: "/api/:path*",
        destination: `${apiUrl}/api/:path*`,
      },
      {
        source: "/api-docs/:path*",
        destination: `${apiUrl}/api-docs/:path*`,
      },
      {
        source: "/posters/:path*",
        destination: `${apiUrl}/posters/:path*`,
      },
    ];
  },
};

export default nextConfig;
