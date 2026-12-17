import type { Metadata } from "next";
import { JetBrains_Mono, Plus_Jakarta_Sans } from "next/font/google";
import { getSessionUser } from "@/lib/auth";
import { SiteHeader } from "@/components/SiteHeader";
import "./globals.css";

const plusJakarta = Plus_Jakarta_Sans({
  subsets: ["latin"],
  weight: ["400", "500", "600", "700", "800"],
  display: "swap",
});

const jetbrainsMono = JetBrains_Mono({
  subsets: ["latin"],
  weight: ["400", "500", "600", "700"],
  variable: "--font-noc-mono",
  display: "swap",
});

export const metadata: Metadata = {
  title: "WiHub — Tela inicial leve e cinema para Android TV",
  description:
    "Filmes, séries, estreias e TV ao vivo reunidos em uma tela inicial leve para sua Android TV. 30 dias grátis sem cartão.",
};

export default async function RootLayout({ children }: { children: React.ReactNode }) {
  const user = await getSessionUser().catch(() => null);

  return (
    <html lang="pt-BR" className={`${plusJakarta.className} ${jetbrainsMono.variable}`}>
      <body>
        <SiteHeader isLoggedIn={Boolean(user)}>{children}</SiteHeader>
      </body>
    </html>
  );
}
