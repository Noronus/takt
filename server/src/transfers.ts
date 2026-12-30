// Changes at main stations: MOTIS takes the plain walking time (2 min from the tram to the S-Bahn at Leipzig Hbf),
// which is too short with stairs, crowds and finding the platform. Between tram/bus and train at a "Hbf" there have
// to be at least MIN_HBF seconds. A general minimum (MOTIS' minTransferTime) would also drop good changes at
// ordinary stops, so only journeys that break this rule are replaced.

export const MIN_HBF = 5 * 60

interface Place { name: string, t: number | null, rt: number | null }
interface Leg { mode: string, from: Place, to: Place }
interface Journey { transfers: number, legs: Leg[] }

const HBF = /\b(Hbf|Hauptbahnhof)\b/i
const isRail = (m: string) => m === 'sbahn' || m === 'train'
const start = (it: Journey) => { const p = it.legs[0]?.from; return p?.rt ?? p?.t ?? 0 }
const end = (it: Journey) => { const p = it.legs[it.legs.length - 1]?.to; return p?.rt ?? p?.t ?? 0 }

/** Does this journey change between tram/bus and train at a main station in less than MIN_HBF? */
export function tightAtHbf(it: Journey): boolean {
  const rides = it.legs.filter(l => l.mode !== 'walk')
  for (let i = 1; i < rides.length; i++) {
    const a = rides[i - 1], b = rides[i]
    if (isRail(a.mode) === isRail(b.mode) || !(HBF.test(a.to.name) || HBF.test(b.from.name))) continue
    const arr = a.to.rt ?? a.to.t, dep = b.from.rt ?? b.from.t
    if (arr != null && dep != null && dep - arr < MIN_HBF) return true
  }
  return false
}

/** Seconds in a MOTIS page cursor ("LATER|1798717020"), the edges of the time window a page covers. */
const cursorTime = (c: string | null) => { const n = Number(c?.split('|')[1]); return c && n > 0 ? n : null }

/**
 * One page without tight changes: the other journeys of [its], plus those of [strict] (the same search with a
 * minimum transfer time) that fall into the page's time window and are not worse than one already there.
 * If nothing would be left, the page stays as it is: a tight connection is better than none.
 */
export function replaceTight<T extends Journey>(its: T[], strict: T[], prev: string | null, next: string | null, arriveBy: boolean): T[] {
  const out = its.filter(it => !tightAtHbf(it))
  const from = cursorTime(prev) ?? -Infinity, to = cursorTime(next) ?? Infinity
  const at = arriveBy ? end : start
  const usable = strict.filter(it => !tightAtHbf(it))
  const inWindow = usable.filter(it => at(it) >= from && at(it) <= to)
  for (const s of inWindow.length || out.length ? inWindow : usable) {
    if (!out.some(k => start(k) >= start(s) && end(k) <= end(s) && k.transfers <= s.transfers)) out.push(s)
  }
  return out.length ? out.sort((a, b) => start(a) - start(b) || end(a) - end(b)) : its
}
