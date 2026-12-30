// TAIGA Intelligence Division — Trusted Five-Agent Backend Worker
// Reads PENDING jobs from Firestore intelligenceJobs/{jobId}, gathers verified match records,
// runs the requested specialist analyst via Gemini or Claude (server-side keys only), validates
// structured JSON + evidence IDs + Psychologist guardrails, and writes intelligenceFindings/{jobId}.

const ANTHROPIC_KEY = process.env.ANTHROPIC_API_KEY || '';
const GEMINI_KEY = process.env.GEMINI_API_KEY || '';
const MODEL_OVERRIDE = (process.env.INTEL_MODEL || '').trim();
const MAX_PER_RUN = 5;

const AGENT_PROMPTS = {
  strategist: 'You are THE STRATEGIST. Analyze tactical tendencies, discipline strengths, and concrete adjustments. Cite match IDs. Never claim private unobservable intent.',
  statistician: 'You are THE STATISTICIAN. Explain the exact provided deterministic numbers, streaks, and anomalies. Never invent numbers not present in FACTS. Disclose small sample sizes.',
  psychologist: 'You are THE PSYCHOLOGIST (strictly observable behavior scope). Analyze consistency and post-loss recovery patterns only. STRICTLY FORBIDDEN: any clinical diagnosis, disorder name, or claims about private feelings/hidden motives.',
  scout: 'You are THE SCOUT. Compare the subject against TAIGA opponents using only the provided match records. Explicitly flag any speculation.',
  forecaster: 'You are THE FORECASTER. Estimate next-match probabilities and uncertainty bounds from the provided historical outcomes. Disclose sample-size limits.',
};

const PSYCH_BANNED = /\b(depress(ed|ion)|anxiety disorder|adhd|bipolar|narcissis\w*|psychopath|sociopath|neurotic|trauma|mental (illness|disorder)|clinical(ly)? diagnos\w*|secretly (wanted|felt|feared)|subconscious|hidden motive)\b/i;

function systemPrompt(agent) {
  return [
    AGENT_PROMPTS[agent] || AGENT_PROMPTS.statistician,
    'Return STRICT JSON ONLY with no markdown fences matching this schema:',
    '{"summary":"string","findings":[{"claim":"string","evidenceIds":["matchId"],"confidence":0.75}],"limitations":["string"]}',
    'Every evidenceId MUST come directly from the provided ALLOWED_EVIDENCE_IDS list.',
  ].join('\n');
}

async function callModel(agent, promptUser) {
  if (GEMINI_KEY) {
    const model = MODEL_OVERRIDE || 'gemini-flash-latest';
    const res = await fetch(`https://generativelanguage.googleapis.com/v1beta/models/${model}:generateContent`, {
      method: 'POST',
      headers: { 'content-type': 'application/json', 'x-goog-api-key': GEMINI_KEY },
      body: JSON.stringify({
        systemInstruction: { parts: [{ text: systemPrompt(agent) }] },
        contents: [{ role: 'user', parts: [{ text: promptUser }] }],
        generationConfig: { responseMimeType: 'application/json', temperature: 0.3, maxOutputTokens: 1200 },
      }),
    });
    const json = await res.json().catch(() => ({}));
    if (!res.ok) throw new Error(`Gemini ${res.status}: ${JSON.stringify(json).slice(0, 250)}`);
    const text = (json.candidates?.[0]?.content?.parts || []).filter((p) => !p.thought).map((p) => p.text || '').join('');
    return { text, model };
  }
  if (ANTHROPIC_KEY) {
    const model = MODEL_OVERRIDE || 'claude-sonnet-5-5';
    const res = await fetch('https://api.anthropic.com/v1/messages', {
      method: 'POST',
      headers: { 'content-type': 'application/json', 'x-api-key': ANTHROPIC_KEY, 'anthropic-version': '2023-06-01' },
      body: JSON.stringify({
        model,
        max_tokens: 1200,
        system: systemPrompt(agent),
        messages: [{ role: 'user', content: promptUser }],
      }),
    });
    const json = await res.json().catch(() => ({}));
    if (!res.ok) throw new Error(`Claude ${res.status}: ${JSON.stringify(json).slice(0, 250)}`);
    const text = (json.content || []).filter((b) => b.type === 'text').map((b) => b.text).join('');
    return { text, model };
  }
  throw new Error('No GEMINI_API_KEY or ANTHROPIC_API_KEY configured');
}

function validateOutput(agent, parsed, allowedEvidenceIds) {
  const errors = [];
  if (!parsed || typeof parsed.summary !== 'string' || !parsed.summary.trim()) errors.push('missing summary');
  if (!Array.isArray(parsed?.findings) || parsed.findings.length === 0) errors.push('missing findings');
  const fullText = [parsed?.summary || '', ...(parsed?.findings || []).map((f) => f?.claim || '')].join('\n');
  if (agent === 'psychologist' && PSYCH_BANNED.test(fullText)) {
    errors.push('psychologist scope violation');
  }
  for (const f of parsed?.findings || []) {
    if (!Array.isArray(f.evidenceIds) || f.evidenceIds.length === 0) errors.push('finding missing evidenceIds');
    else if (f.evidenceIds.some((id) => !allowedEvidenceIds.has(String(id)))) errors.push('unresolvable evidenceId');
  }
  return errors;
}

async function main() {
  if (!process.env.FIREBASE_SERVICE_ACCOUNT || (!GEMINI_KEY && !ANTHROPIC_KEY)) {
    console.log('Missing FIREBASE_SERVICE_ACCOUNT or AI key; exiting.');
    return;
  }
  const { initializeApp, cert, getApps } = await import('firebase-admin/app');
  const { getFirestore } = await import('firebase-admin/firestore');
  if (!getApps().length) {
    initializeApp({ credential: cert(JSON.parse(process.env.FIREBASE_SERVICE_ACCOUNT)) });
  }
  const db = getFirestore();

  const jobsSnap = await db.collection('intelligenceJobs')
    .where('status', '==', 'PENDING')
    .limit(MAX_PER_RUN)
    .get();

  if (jobsSnap.empty) {
    console.log('No pending intelligence jobs.');
    return;
  }

  const matchesSnap = await db.collection('matches').orderBy('at', 'desc').limit(100).get();
  const allMatches = matchesSnap.docs.map((d) => ({ id: d.id, ...d.data() }));

  for (const jobDoc of jobsSnap.docs) {
    const job = jobDoc.data();
    const agent = String(job.agent || 'statistician').toLowerCase();
    const subject = String(job.subjectPlayerId || '');
    const relevant = allMatches.filter((m) => {
      const scores = m.scores || {};
      const order = Array.isArray(m.order) ? m.order : [];
      const winner = String(m.winner || '');
      return subject in scores || order.includes(subject) || winner.includes(subject);
    }).slice(0, 25);

    const allowedIds = new Set(relevant.map((m) => `${m.game}:${m.id}`));
    if (allowedIds.size === 0) allowedIds.add('archive-baseline');

    const facts = JSON.stringify({
      subjectPlayerId: subject,
      allowedEvidenceIds: [...allowedIds],
      matches: relevant.map((m) => ({
        evidenceId: `${m.game}:${m.id}`,
        game: m.game,
        date: m.date,
        scores: m.scores,
        order: m.order,
        winner: m.winner,
      })),
    });

    try {
      const { text, model } = await callModel(agent, `FACTS:\n${facts}`);
      const cleanJson = text.replace(/^```json\s*|\s*```$/g, '').trim();
      const parsed = JSON.parse(cleanJson);
      const violations = validateOutput(agent, parsed, allowedIds);

      if (violations.length > 0) {
        await jobDoc.ref.update({ status: 'QUARANTINED', violations, updatedAt: Date.now() });
        continue;
      }

      const now = Date.now();
      await db.collection('intelligenceFindings').document(jobDoc.id).set({
        agent,
        subjectPlayerId: subject,
        matchId: job.matchId || null,
        summary: parsed.summary,
        findings: parsed.findings,
        limitations: Array.isArray(parsed.limitations) ? parsed.limitations : [],
        visibility: 'group',
        generatedAt: now,
        modelVersion: model,
        promptVersion: 'v1',
        schemaVersion: 'v1',
      });
      await jobDoc.ref.update({ status: 'COMPLETED', updatedAt: now });
      console.log(`Completed intelligence job ${jobDoc.id} (${agent}/${subject})`);
    } catch (err) {
      await jobDoc.ref.update({ status: 'FAILED', error: String(err.message || err).slice(0, 300), updatedAt: Date.now() });
      console.error(`Failed intelligence job ${jobDoc.id}:`, err);
    }
  }
}

main().catch((e) => { console.error(e); process.exit(1); });
