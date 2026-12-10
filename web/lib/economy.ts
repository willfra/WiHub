export interface MonthlyUsageInput {
  titlesWatched30d: number;
  minutesWatched30d: number;
  liveSessions30d: number;
}

export interface EconomyReport {
  titlesWatched30d: number;
  minutesWatched30d: number;
  hoursFormatted: string;
  liveSessions30d: number;
  estimatedMarketMinBrl: number;
  estimatedMarketMaxBrl: number;
  headline: string;
  comparisonLine: string;
  supportCallout: string;
}

/**
 * Computes a transparent, honest value & savings anchor from real 30-day usage without suggesting a fixed price.
 * Benchmarks reflect typical Brazilian combined monthly cost of 3–5 separate streaming + live TV packages.
 */
export function buildEconomyReport(usage: MonthlyUsageInput): EconomyReport {
  const titles = Math.max(0, Math.floor(usage.titlesWatched30d || 0));
  const minutes = Math.max(0, Math.floor(usage.minutesWatched30d || 0));
  const live = Math.max(0, Math.floor(usage.liveSessions30d || 0));

  const hours = Math.floor(minutes / 60);
  const remMin = minutes % 60;
  const hoursFormatted =
    hours > 0 && remMin > 0
      ? `${hours}h ${remMin}min`
      : hours > 0
      ? `${hours}h`
      : `${minutes}min`;

  // Estimate market equivalent range (BRL/month) based on active usage mix (VOD + Live TV)
  const hasVod = titles > 0 || minutes >= 30;
  const hasLive = live > 0;
  let minBrl = 150;
  let maxBrl = 240;
  if (hasVod && hasLive) {
    minBrl = 210;
    maxBrl = 320;
  } else if (titles >= 12 || hours >= 20) {
    minBrl = 190;
    maxBrl = 280;
  }

  const headline =
    titles > 0 && minutes >= 15
      ? `Nos últimos 30 dias você assistiu ${titles} título(s) (${hoursFormatted}) no WiHub.`
      : live > 0
      ? `Você acompanhou ${live} sessões de TV ao vivo no WiHub neste mês.`
      : `Todo o seu entretenimento reunido em um só lugar, direto na TV.`;

  const comparisonLine = `Assinar separadamente os principais serviços de streaming e TV por assinatura costuma custar entre R$ ${minBrl} e R$ ${maxBrl} por mês.`;

  const supportCallout =
    "No WiHub não existe preço fixo: você escolhe quanto faz sentido contribuir este mês (qualquer valor a partir de R$ 1,00 via PIX ou Cartão).";

  return {
    titlesWatched30d: titles,
    minutesWatched30d: minutes,
    hoursFormatted,
    liveSessions30d: live,
    estimatedMarketMinBrl: minBrl,
    estimatedMarketMaxBrl: maxBrl,
    headline,
    comparisonLine,
    supportCallout,
  };
}
