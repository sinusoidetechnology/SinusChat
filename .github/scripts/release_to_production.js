#!/usr/bin/env node

const fs = require('fs');
const path = require('path');
const { google } = require('googleapis');

const packageName = process.env.PACKAGE_NAME || 'pl.sinusoide.sinuschat';
const keyFile = process.env.PLAY_SERVICE_ACCOUNT_PATH;
const versionName = process.env.VERSION_NAME;
const versionCode = parseInt(process.env.VERSION_CODE || '', 10);
const notesPath = path.join(__dirname, '..', 'play-notes.json');

function readNotes() {
  const notes = Object.entries(JSON.parse(fs.readFileSync(notesPath, 'utf8')));
  if (notes.length === 0) throw new Error('play-notes.json is empty');
  for (const [language, text] of notes) {
    if (!text.trim() || [...text].length > 500) {
      throw new Error(`Release notes for ${language} must have 1-500 characters`);
    }
  }
  return notes.map(([language, text]) => ({ language, text }));
}

async function main() {
  if (!keyFile || !fs.existsSync(keyFile)) throw new Error('Service account file not found');
  if (!versionName || !Number.isInteger(versionCode)) throw new Error('VERSION_NAME or VERSION_CODE is missing');

  const releaseNotes = readNotes();
  const auth = new google.auth.GoogleAuth({
    keyFile,
    scopes: ['https://www.googleapis.com/auth/androidpublisher'],
  });
  const play = google.androidpublisher({ version: 'v3', auth });
  const edit = await play.edits.insert({ packageName });
  const editId = edit.data.id;

  try {
    const current = await play.edits.tracks.get({ packageName, editId, track: 'production' });
    const codes = (current.data.releases || [])
      .filter((release) => release.status !== 'draft')
      .flatMap((release) => release.versionCodes || [])
      .map(Number);

    if (codes.some((code) => code >= versionCode)) {
      console.log(`Production already has version code ${Math.max(...codes)}. Nothing to release.`);
      await play.edits.delete({ packageName, editId });
      return;
    }

    await play.edits.tracks.update({
      packageName,
      editId,
      track: 'production',
      requestBody: {
        track: 'production',
        releases: [
          {
            name: versionName,
            versionCodes: [String(versionCode)],
            status: 'completed',
            releaseNotes,
          },
        ],
      },
    });
    await play.edits.commit({ packageName, editId });
    console.log(`Version ${versionName} (${versionCode}) was sent to production.`);
  } catch (err) {
    await play.edits.delete({ packageName, editId }).catch(() => {});
    throw err;
  }
}

main().catch((err) => {
  console.error(`::error::Google Play production release failed: ${err.message || err}`);
  process.exit(1);
});
