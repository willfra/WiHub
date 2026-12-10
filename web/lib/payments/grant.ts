import { getSql } from "../db";
import { computeExtendedPaidUntil } from "../entitlement";

/**
 * Idempotently credits +days_granted onto user's subscription when a payment is approved.
 * Safe against concurrent or repeated webhooks from Mercado Pago.
 */
export async function grantPaymentIfNotGranted(
  paymentId: string,
  nowMs: number = Date.now()
): Promise<{ granted: boolean; userId?: string; paidUntilIso?: string }> {
  const sql = getSql();

  // Atomic conditional update: only one concurrent caller can flip granted_at from NULL to NOW()
  const updated = await sql`
    UPDATE payments
    SET status = 'approved', granted_at = NOW()
    WHERE id = ${paymentId}
      AND granted_at IS NULL
    RETURNING user_id, days_granted
  `;
  if (updated.length === 0) {
    return { granted: false };
  }

  const userId = updated[0].user_id as string;
  const daysGranted = Number(updated[0].days_granted || 30);

  const subRows = await sql`
    SELECT trial_ends_at, paid_until FROM subscriptions WHERE user_id = ${userId} LIMIT 1
  `;
  const curTrial = subRows[0]?.trial_ends_at
    ? new Date(subRows[0].trial_ends_at as string).getTime()
    : null;
  const curPaid = subRows[0]?.paid_until
    ? new Date(subRows[0].paid_until as string).getTime()
    : null;

  const nextPaidMs = computeExtendedPaidUntil(curPaid, curTrial, nowMs, daysGranted);
  const nextPaidIso = new Date(nextPaidMs).toISOString();

  await sql`
    INSERT INTO subscriptions (user_id, paid_until, updated_at)
    VALUES (${userId}, ${nextPaidIso}, NOW())
    ON CONFLICT (user_id) DO UPDATE
    SET paid_until = ${nextPaidIso},
        updated_at = NOW()
  `;

  return { granted: true, userId, paidUntilIso: nextPaidIso };
}
