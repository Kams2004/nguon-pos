/**
 * The sale in progress per cashier, kept while they visit another tab of
 * the till (Scanner, Mes ventes) — never across a logout: whoever logs in
 * starts on a new sale.
 */
export const saleDrafts = new Map<string, unknown>();

export function forgetSaleDrafts(): void {
  saleDrafts.clear();
}
