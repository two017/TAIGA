import test from 'node:test';
import assert from 'node:assert/strict';
import { settleWagerPool, planVerifiedMatchEntries, aggregateBalances, ledgerDocId } from './worker.mjs';

test('pari-mutuel settlement conserves exact total TGC with odd remainder', () => {
  const pool = { poolId: 'p1', participants: ['ARYK', 'ARYR', 'NIKK', 'AYUR'], matchTitle: 'Ludo #16' };
  const bets = [
    { betId: 'b1', bettorId: 'ARYK', backedPlayerId: 'ARYK', amount: 100, placedAt: 10 },
    { betId: 'b2', bettorId: 'AYUR', backedPlayerId: 'ARYK', amount: 100, placedAt: 11 },
    { betId: 'b3', bettorId: 'NIKK', backedPlayerId: 'ARYK', amount: 100, placedAt: 12 },
    { betId: 'b4', bettorId: 'ARYR', backedPlayerId: 'ARYR', amount: 100, placedAt: 13 },
  ];
  const res = settleWagerPool(pool, bets, ['ARYK']);
  assert.equal(res.kind, 'PARI_MUTUEL_PAYOUT');
  assert.equal(res.payouts.reduce((s, p) => s + p.payout, 0), 400);
  assert.equal(res.payouts.reduce((s, p) => s + p.netProfit, 0), 0);
  assert.equal(res.payouts.find((p) => p.betId === 'b1').payout, 134);
  assert.equal(res.payouts.find((p) => p.betId === 'b4').payout, 0);
});

test('unopposed or no-winner pools refund 100% cleanly', () => {
  const pool = { poolId: 'p2', participants: ['ARYK', 'ARYR'] };
  const bets = [
    { betId: 'b1', bettorId: 'ARYK', backedPlayerId: 'ARYK', amount: 500, placedAt: 10 },
    { betId: 'b2', bettorId: 'NIKK', backedPlayerId: 'ARYK', amount: 250, placedAt: 11 },
  ];
  const unopposed = settleWagerPool(pool, bets, ['ARYK']);
  assert.equal(unopposed.kind, 'REFUND_ALL');
  assert.ok(unopposed.payouts.every((p) => p.refunded && p.netProfit === 0));

  const nobodyWon = settleWagerPool(pool, bets, ['ARYR']);
  assert.equal(nobodyWon.kind, 'REFUND_ALL');
  assert.ok(nobodyWon.payouts.every((p) => p.payout === p.stake));
});

test('balance aggregation keeps ARYK leadership asset separate from spendable TGC', () => {
  const balances = aggregateBalances([
    { playerId: 'ARYK', amount: 15000, type: 'LEADERSHIP_PREMIUM', status: 'POSTED' },
    { playerId: 'ARYK', amount: 500, type: 'MATCH_PERFORMANCE', status: 'POSTED' },
    { playerId: 'ARYK', amount: -200, type: 'WAGER_STAKE', status: 'POSTED' },
    { playerId: 'ARYK', amount: 350, type: 'WAGER_PAYOUT', status: 'POSTED' },
  ]);
  assert.equal(balances.ARYK.leadershipPremium, 15000);
  assert.equal(balances.ARYK.earned, 500);
  assert.equal(balances.ARYK.wagerNet, 150);
  assert.equal(balances.ARYK.netWorth, 15650);
  assert.equal(balances.ARYK.spendable, 650);
});

test('verified match planner produces deterministic idempotent keys', () => {
  const cmds = planVerifiedMatchEntries('m-99', { game: 'ludo', order: ['ARYR', 'ARYK', 'NIKK', 'AYUR'] });
  assert.equal(cmds.length, 7); // 4 participation + 3 positive ranked bonuses
  assert.equal(ledgerDocId(cmds[0].sourceKey), ledgerDocId(cmds[0].sourceKey));
});
