// TAIGA Wealth & Wager Settlement Worker
// Server-authoritative processor that:
// 1. Settles peer-verified matches (matchVerifications/{matchId}) into idempotent wealthLedger rows.
// 2. Credits peer-approved strategic contributions (wealthContributions/{id}).
// 3. Settles locked/completed wager pools (wagerPools/{poolId}) using exact zero-sum pari-mutuel math.
// 4. Rebuilds authoritative wealthBalances/{playerId} projections from posted wealthLedger entries.

import { createHash } from 'node:crypto';
import { resolve } from 'node:path';
import { fileURLToPath } from 'node:url';

export const AUTHORIZED_MEMBERS = ['ARYK', 'ARYR', 'NIKK', 'AYUR'];
export const LEADER_PLAYER_ID = 'ARYK';
export const DEFAULT_POLICY_VERSION = 1;
export const DEFAULT_LEADERSHIP_PREMIUM_TGC = 15000;

export const DEFAULT_GAME_POLICIES = {
  ludo: { mode: 'RANKED_4', participation: 100, ranked: [400, 200, 100, 0] },
  pool: { mode: 'PLAYER_TALLY', participation: 100, win: 300, draw: 150 },
  bingo: { mode: 'PLAYER_TALLY', participation: 75, win: 200, draw: 100 },
  rps: { mode: 'PLAYER_TALLY', participation: 50, win: 150, draw: 75 },
  cricket: { mode: 'HEAD_TO_HEAD', participation: 100, win: 300, draw: 150 },
  race1: { mode: 'PLAYER_TALLY', participation: 100, win: 275, draw: 125 },
  among: { mode: 'PLAYER_TALLY', participation: 75, win: 225, draw: 100 },
  pfl: { mode: 'HEAD_TO_HEAD', participation: 75, win: 225, draw: 110 },
  handc: { mode: 'WINNER_ONLY', participation: 75, win: 200, draw: 100 },
  dots: { mode: 'PLAYER_TALLY', participation: 75, win: 200, draw: 100 },
  duel: { mode: 'HEAD_TO_HEAD', participation: 100, win: 320, draw: 160 },
  digit: { mode: 'WINNER_ONLY', participation: 60, win: 180, draw: 90 },
};

export function ledgerDocId(sourceKey) {
  return createHash('sha256').update(String(sourceKey)).digest('hex').slice(0, 32);
}

/**
 * Exact zero-sum pari-mutuel integer settlement (mirrors WealthWager.kt to the single TGC).
 */
export function settleWagerPool(pool, bets, winnerIds, voided = false) {
  const participants = Array.isArray(pool.participants) ? pool.participants : [];
  const validBets = (bets || []).filter(
    (b) =>
      AUTHORIZED_MEMBERS.includes(b.bettorId) &&
      participants.includes(b.backedPlayerId) &&
      Number.isInteger(b.amount) &&
      b.amount > 0,
  );

  const totalPool = validBets.reduce((sum, b) => sum + b.amount, 0);
  if (validBets.length === 0) {
    return { kind: 'REFUND_ALL', totalPool: 0, winningStake: 0, payouts: [], note: 'No valid wagers.' };
  }

  const refundAll = (note) => ({
    kind: 'REFUND_ALL',
    totalPool,
    winningStake: 0,
    payouts: validBets.map((b) => ({
      betId: b.betId,
      bettorId: b.bettorId,
      backedPlayerId: b.backedPlayerId,
      stake: b.amount,
      payout: b.amount,
      netProfit: 0,
      refunded: true,
    })),
    note,
  });

  if (voided) return refundAll('Pool voided — all stakes refunded 100%.');

  const validWinners = new Set((winnerIds || []).filter((w) => participants.includes(w)));
  if (validWinners.size === 0) return refundAll('No decisive winner — all stakes refunded 100%.');

  const winningBets = validBets.filter((b) => validWinners.has(b.backedPlayerId));
  const winningStake = winningBets.reduce((sum, b) => sum + b.amount, 0);

  if (winningStake === 0) return refundAll('Nobody backed the winner — all stakes refunded 100%.');
  if (winningStake === totalPool) return refundAll('Unopposed pool — all stakes refunded 100%.');

  const bigTotal = BigInt(totalPool);
  const bigWin = BigInt(winningStake);

  const shares = winningBets.map((bet) => {
    const num = BigInt(bet.amount) * bigTotal;
    return {
      bet,
      floorPayout: Number(num / bigWin),
      remainderNum: num % bigWin,
    };
  });

  const floorSum = shares.reduce((acc, s) => acc + s.floorPayout, 0);
  const leftover = totalPool - floorSum;

  const bonusSet = new Set(
    [...shares]
      .sort((a, b) => {
        if (b.remainderNum !== a.remainderNum) return b.remainderNum > a.remainderNum ? 1 : -1;
        if ((a.bet.placedAt || 0) !== (b.bet.placedAt || 0)) return (a.bet.placedAt || 0) - (b.bet.placedAt || 0);
        return String(a.bet.betId).localeCompare(String(b.bet.betId));
      })
      .slice(0, leftover)
      .map((s) => s.bet.betId),
  );

  const payoutMap = new Map(
    shares.map((s) => [s.bet.betId, s.floorPayout + (bonusSet.has(s.bet.betId) ? 1 : 0)]),
  );

  const payouts = validBets.map((b) => {
    const payout = payoutMap.get(b.betId) ?? 0;
    return {
      betId: b.betId,
      bettorId: b.bettorId,
      backedPlayerId: b.backedPlayerId,
      stake: b.amount,
      payout,
      netProfit: payout - b.amount,
      refunded: false,
    };
  });

  const paidSum = payouts.reduce((acc, p) => acc + p.payout, 0);
  const netSum = payouts.reduce((acc, p) => acc + p.netProfit, 0);
  if (paidSum !== totalPool || netSum !== 0) {
    throw new Error(`Zero-sum conservation error: paid=${paidSum} totalPool=${totalPool} net=${netSum}`);
  }

  return {
    kind: 'PARI_MUTUEL_PAYOUT',
    totalPool,
    winningStake,
    payouts,
    note: `Settled zero-sum pool (${totalPool} TGC) for ${[...validWinners].sort().join(', ')}.`,
  };
}

/** Plans idempotent participation + performance commands for a verified match. */
export function planVerifiedMatchEntries(matchId, match, policyVersion = DEFAULT_POLICY_VERSION) {
  const gp = DEFAULT_GAME_POLICIES[match.game];
  if (!gp) return [];
  const scores = match.scores || {};
  const order = Array.isArray(match.order) ? match.order : [];
  const rawWinners = String(match.winner || '')
    .split(/[&,]/)
    .map((s) => s.trim())
    .filter(Boolean);

  const participants = [...new Set([...Object.keys(scores), ...order, ...rawWinners])]
    .filter((p) => AUTHORIZED_MEMBERS.includes(p))
    .sort();
  if (participants.length < 2) return [];

  const perf = new Map();
  if (gp.mode === 'RANKED_4' && order.length >= 2) {
    order.forEach((p, idx) => {
      const bonus = gp.ranked[idx] || 0;
      if (bonus > 0) perf.set(p, { amount: bonus, desc: `${match.game.toUpperCase()} finish #${idx + 1}` });
    });
  } else if (gp.mode === 'PLAYER_TALLY' && Object.keys(scores).length >= 2) {
    const vals = Object.values(scores).filter((v) => typeof v === 'number' && v >= 0);
    if (vals.length >= 2) {
      const top = Math.max(...vals);
      const winners = Object.entries(scores)
        .filter(([k, v]) => AUTHORIZED_MEMBERS.includes(k) && v === top)
        .map(([k]) => k);
      const bonus = winners.length > 1 ? gp.draw : gp.win;
      if (bonus > 0) winners.forEach((p) => perf.set(p, { amount: bonus, desc: `${match.game.toUpperCase()} tally result (${top})` }));
    }
  } else if (rawWinners.length > 0) {
    const validW = rawWinners.filter((w) => participants.includes(w));
    const bonus = validW.length > 1 ? gp.draw : gp.win;
    if (bonus > 0) validW.forEach((p) => perf.set(p, { amount: bonus, desc: `${match.game.toUpperCase()} verified victory` }));
  }

  const out = [];
  for (const playerId of participants) {
    if (gp.participation > 0) {
      out.push({
        playerId,
        amount: gp.participation,
        type: 'MATCH_PARTICIPATION',
        sourceId: String(matchId),
        sourceKey: `match:${matchId}:rev:1:player:${playerId}:policy:${policyVersion}:participation`,
        policyVersion,
        description: `${match.game.toUpperCase()} verified match participation`,
      });
    }
    const pBonus = perf.get(playerId);
    if (pBonus) {
      out.push({
        playerId,
        amount: pBonus.amount,
        type: 'MATCH_PERFORMANCE',
        sourceId: String(matchId),
        sourceKey: `match:${matchId}:rev:1:player:${playerId}:policy:${policyVersion}:performance`,
        policyVersion,
        description: pBonus.desc,
      });
    }
  }
  return out;
}

/** Rebuilds per-player balances from posted ledger entries. */
export function aggregateBalances(entries) {
  const byPlayer = Object.fromEntries(
    AUTHORIZED_MEMBERS.map((p) => [
      p,
      { playerId: p, earned: 0, leadershipPremium: 0, wagerNet: 0, adjustments: 0, netWorth: 0, spendable: 0, postedEntryCount: 0 },
    ]),
  );

  for (const tx of entries) {
    if (tx.status !== 'POSTED' || !byPlayer[tx.playerId]) continue;
    const row = byPlayer[tx.playerId];
    row.postedEntryCount += 1;
    const amt = Number(tx.amount) || 0;
    if (tx.type === 'LEADERSHIP_PREMIUM') row.leadershipPremium += amt;
    else if (tx.type === 'WAGER_STAKE' || tx.type === 'WAGER_PAYOUT' || tx.type === 'WAGER_REFUND') row.wagerNet += amt;
    else if (tx.type === 'ADJUSTMENT') row.adjustments += amt;
    else row.earned += amt;
  }

  for (const row of Object.values(byPlayer)) {
    row.netWorth = row.earned + row.leadershipPremium + row.wagerNet + row.adjustments;
    row.spendable = Math.max(0, row.netWorth - row.leadershipPremium);
  }
  return byPlayer;
}

async function writeIdempotentLedgerEntry(db, entry, createdBy = 'wealth-worker') {
  const id = ledgerDocId(entry.sourceKey);
  const ref = db.collection('wealthLedger').doc(id);
  return db.runTransaction(async (tx) => {
    const snap = await tx.get(ref);
    if (snap.exists) return false;
    tx.create(ref, {
      transactionId: id,
      playerId: entry.playerId,
      amount: entry.amount,
      type: entry.type,
      sourceId: entry.sourceId,
      sourceKey: entry.sourceKey,
      policyVersion: entry.policyVersion ?? DEFAULT_POLICY_VERSION,
      description: entry.description,
      createdAt: Date.now(),
      createdBy,
      status: 'POSTED',
    });
    return true;
  });
}

async function main() {
  if (!process.env.FIREBASE_SERVICE_ACCOUNT) {
    console.log('No FIREBASE_SERVICE_ACCOUNT configured; exiting.');
    return;
  }
  const { initializeApp, cert, getApps } = await import('firebase-admin/app');
  const { getFirestore } = await import('firebase-admin/firestore');
  if (!getApps().length) {
    initializeApp({ credential: cert(JSON.parse(process.env.FIREBASE_SERVICE_ACCOUNT)) });
  }
  const db = getFirestore();

  // 1. Ensure ARYK's explicit leadership valuation asset exists once for policy v1
  await writeIdempotentLedgerEntry(db, {
    playerId: LEADER_PLAYER_ID,
    amount: DEFAULT_LEADERSHIP_PREMIUM_TGC,
    type: 'LEADERSHIP_PREMIUM',
    sourceId: `policy:${DEFAULT_POLICY_VERSION}`,
    sourceKey: `leadership:${LEADER_PLAYER_ID}:policy:${DEFAULT_POLICY_VERSION}`,
    policyVersion: DEFAULT_POLICY_VERSION,
    description: `Permanent leadership valuation premium (policy v${DEFAULT_POLICY_VERSION})`,
  });

  // 2. Settle peer-verified matches
  const verSnap = await db.collection('matchVerifications').where('status', '==', 'PEER_CONFIRMED').limit(50).get();
  for (const vDoc of verSnap.docs) {
    const matchSnap = await db.collection('matches').doc(vDoc.id).get();
    if (!matchSnap.exists) continue;
    const cmds = planVerifiedMatchEntries(vDoc.id, matchSnap.data());
    for (const cmd of cmds) {
      await writeIdempotentLedgerEntry(db, cmd);
    }
  }

  // 3. Settle wager pools marked READY_TO_SETTLE or VOIDED
  const poolsSnap = await db.collection('wagerPools').where('status', 'in', ['READY_TO_SETTLE', 'VOIDED']).limit(20).get();
  for (const poolDoc of poolsSnap.docs) {
    const pool = { poolId: poolDoc.id, ...poolDoc.data() };
    const betsSnap = await poolDoc.ref.collection('bets').get();
    const bets = betsSnap.docs.map((d) => ({ betId: d.id, ...d.data() }));
    const settlement = settleWagerPool(pool, bets, pool.winnerIds || [], pool.status === 'VOIDED');

    for (const p of settlement.payouts) {
      // Record stake debit + payout/refund credit idempotently
      await writeIdempotentLedgerEntry(db, {
        playerId: p.bettorId,
        amount: -p.stake,
        type: 'WAGER_STAKE',
        sourceId: pool.poolId,
        sourceKey: `wager:${pool.poolId}:bet:${p.betId}:stake`,
        description: `Wager stake on ${p.backedPlayerId} (${pool.matchTitle})`,
      });
      if (p.payout > 0) {
        await writeIdempotentLedgerEntry(db, {
          playerId: p.bettorId,
          amount: p.payout,
          type: p.refunded ? 'WAGER_REFUND' : 'WAGER_PAYOUT',
          sourceId: pool.poolId,
          sourceKey: `wager:${pool.poolId}:bet:${p.betId}:payout`,
          description: p.refunded
            ? `Wager refund (${pool.matchTitle})`
            : `Wager payout on ${p.backedPlayerId} (${pool.matchTitle})`,
        });
      }
    }

    await poolDoc.ref.update({
      status: settlement.kind === 'REFUND_ALL' ? 'REFUNDED' : 'SETTLED',
      settlementNote: settlement.note,
      settledAt: Date.now(),
    });
  }

  // 4. Rebuild authoritative wealthBalances projections
  const ledgerSnap = await db.collection('wealthLedger').get();
  const balances = aggregateBalances(ledgerSnap.docs.map((d) => d.data()));
  const batch = db.batch();
  for (const [playerId, b] of Object.entries(balances)) {
    batch.set(db.collection('wealthBalances').doc(playerId), { ...b, updatedAt: Date.now() });
  }
  await batch.commit();
  console.log('Wealth & Wager settlement cycle complete.');
}

const isMain = process.argv[1] && resolve(process.argv[1]) === fileURLToPath(import.meta.url);
if (isMain) {
  main().catch((err) => {
    console.error(err);
    process.exit(1);
  });
}
