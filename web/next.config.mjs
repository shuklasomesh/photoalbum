/** Same-origin API via rewrite: no CORS, and the PWA only ever talks to its own origin. */
const API_ORIGIN = process.env.API_ORIGIN || "http://localhost:8080";

export default {
  poweredByHeader: false,
  async rewrites() {
    return [{ source: "/api/:path*", destination: `${API_ORIGIN}/api/:path*` }];
  },
};
