const {
  initializeTestEnvironment,
  assertFails,
  assertSucceeds,
} = require("@firebase/rules-unit-testing");
const { test, before, after, beforeEach } = require("node:test");
const fs = require("node:fs");

let testEnv;
const PROJECT_ID = process.env.GCP_PROJECT || "demo-no-project";
const ALICE_UID = "alice_uid_123";
const BOB_UID = "bob_uid_456";

const [emulatorHost, emulatorPortStr] = (process.env.FIRESTORE_EMULATOR_HOST || "127.0.0.1:8085").split(":");
const emulatorPort = parseInt(emulatorPortStr, 10);

function pastDate(msAgo = 2000) {
  return new Date(Date.now() - msAgo);
}

before(async () => {
  const rules = fs.readFileSync("./firestore.rules", "utf8");
  testEnv = await initializeTestEnvironment({
    projectId: PROJECT_ID,
    firestore: {
      rules,
      host: emulatorHost,
      port: emulatorPort,
    },
  });
});

after(async () => {
  if (testEnv) {
    await testEnv.cleanup();
  }
});

beforeEach(async () => {
  if (testEnv) {
    await testEnv.clearFirestore();
  }
});

test("Unauthenticated users cannot read or write any user paths", async () => {
  const unauthDb = testEnv.unauthenticatedContext().firestore();
  await assertFails(unauthDb.collection("users").doc(ALICE_UID).get());
  await assertFails(unauthDb.collection("users").doc(ALICE_UID).collection("videos").get());
  await assertFails(
    unauthDb.collection("users").doc(ALICE_UID).set({
      displayName: "Hacker",
      createdAt: pastDate(),
      updatedAt: pastDate(),
    })
  );
  await assertFails(unauthDb.collection("users").get());
});

test("User profile: owner create/update succeeds; createdAt immutability & ghost fields rejected", async () => {
  const aliceDb = testEnv.authenticatedContext(ALICE_UID).firestore();
  const created = pastDate(10000);

  await assertSucceeds(
    aliceDb.collection("users").doc(ALICE_UID).set({
      displayName: "Alice",
      email: "alice@example.com",
      photoURL: "https://example.com/alice.png",
      createdAt: created,
      updatedAt: created,
    })
  );

  // Valid partial update preserving createdAt
  await assertSucceeds(
    aliceDb.collection("users").doc(ALICE_UID).update({
      displayName: "Alice Updated",
      updatedAt: pastDate(1000),
    })
  );

  // Reject mutating immutable createdAt
  await assertFails(
    aliceDb.collection("users").doc(ALICE_UID).update({
      createdAt: pastDate(500),
      updatedAt: pastDate(500),
    })
  );

  // Reject ghost / privilege-escalation field
  await assertFails(
    aliceDb.collection("users").doc(ALICE_UID).update({
      isAdmin: true,
      updatedAt: pastDate(500),
    })
  );

  // Cross-user isolation
  const bobDb = testEnv.authenticatedContext(BOB_UID).firestore();
  await assertFails(bobDb.collection("users").doc(ALICE_UID).get());
  await assertFails(bobDb.collection("users").doc(ALICE_UID).update({ displayName: "Pwned", updatedAt: pastDate() }));
});

test("Settings singletons (app & taste): owner read/write succeeds; cross-user & invalid types fail", async () => {
  const aliceDb = testEnv.authenticatedContext(ALICE_UID).firestore();
  const bobDb = testEnv.authenticatedContext(BOB_UID).firestore();

  await assertSucceeds(
    aliceDb.collection("users").doc(ALICE_UID).collection("settings").doc("app").set({
      theme: "AMOLED_DARK",
      autoplay: true,
      defaultPlaybackSpeed: 1.25,
      defaultQuality: "1080p",
      updatedAt: pastDate(),
    })
  );

  await assertSucceeds(
    aliceDb.collection("users").doc(ALICE_UID).collection("settings").doc("taste").set({
      tagWeights: { Android: 12, AI: 9, Gaming: -6 },
      blockedChannels: ["SpamChannel"],
      pendingInteractionsCount: 2,
      cachedFeed: [
        {
          videoId: "yt_abc123",
          title: "Compose Tips",
          channel: "Android Dev",
          whyRecommended: "Matches your Android & AI likes",
        },
      ],
      lastGeneratedAt: pastDate(5000),
      updatedAt: pastDate(),
    })
  );

  // Reject future timestamp
  await assertFails(
    aliceDb.collection("users").doc(ALICE_UID).collection("settings").doc("taste").update({
      pendingInteractionsCount: 3,
      updatedAt: new Date(Date.now() + 60000),
    })
  );

  // Reject negative pendingInteractionsCount
  await assertFails(
    aliceDb.collection("users").doc(ALICE_UID).collection("settings").doc("taste").update({
      pendingInteractionsCount: -1,
      updatedAt: pastDate(),
    })
  );

  // Cross-user denied
  await assertFails(bobDb.collection("users").doc(ALICE_UID).collection("settings").doc("taste").get());
  await assertFails(bobDb.collection("users").doc(ALICE_UID).collection("settings").doc("app").get());
});

test("Unified videos collection: create, merge/update, AI tags, list query, and bounds enforced", async () => {
  const aliceDb = testEnv.authenticatedContext(ALICE_UID).firestore();
  const bobDb = testEnv.authenticatedContext(BOB_UID).firestore();
  const videoRef = aliceDb.collection("users").doc(ALICE_UID).collection("videos").doc("yt_dQw4w9WgXcQ");

  // Create full unified state
  await assertSucceeds(
    videoRef.set({
      videoId: "dQw4w9WgXcQ",
      title: "Jetpack Compose Deep Dive",
      channel: "Android Developers",
      channelId: "ch_android",
      providerId: "youtube",
      durationSeconds: 1240,
      thumbnail: "https://i.ytimg.com/vi/dQw4w9WgXcQ/hqdefault.jpg",
      watchLater: true,
      reaction: "like",
      notInterested: false,
      watchProgress: 45,
      lastWatchedAt: pastDate(3000),
      tags: {
        category: "Technology",
        subtopics: ["Android", "Compose", "Kotlin"],
        format: "Tutorial",
        vibe: "Educational",
        estimatedMinutes: 21,
      },
      updatedAt: pastDate(),
    })
  );

  // Update watchProgress & reaction=null
  await assertSucceeds(
    videoRef.update({
      watchProgress: 85,
      reaction: null,
      updatedAt: pastDate(500),
    })
  );

  // Owner list query succeeds (including Watch Later filter)
  await assertSucceeds(
    aliceDb.collection("users").doc(ALICE_UID).collection("videos").where("watchLater", "==", true).get()
  );

  // Reject out-of-range watchProgress (> 100)
  await assertFails(
    videoRef.update({
      watchProgress: 150,
      updatedAt: pastDate(),
    })
  );

  // Reject invalid reaction enum
  await assertFails(
    videoRef.update({
      reaction: "love",
      updatedAt: pastDate(),
    })
  );

  // Reject @DocumentId ghost `id` field
  await assertFails(
    aliceDb.collection("users").doc(ALICE_UID).collection("videos").doc("vid_bad").set({
      id: "vid_bad",
      videoId: "vid_bad",
      title: "Bad Doc",
      channel: "Channel",
      watchLater: false,
      notInterested: false,
      watchProgress: 0,
      updatedAt: pastDate(),
    })
  );

  // Cross-user read/list denied
  await assertFails(bobDb.collection("users").doc(ALICE_UID).collection("videos").get());
  await assertFails(bobDb.collection("users").doc(ALICE_UID).collection("videos").doc("yt_dQw4w9WgXcQ").get());
});

test("Playlists, search_history, and signals subcollections enforce ownership and schema", async () => {
  const aliceDb = testEnv.authenticatedContext(ALICE_UID).firestore();
  const bobDb = testEnv.authenticatedContext(BOB_UID).firestore();

  // Playlist create & update
  const plRef = aliceDb.collection("users").doc(ALICE_UID).collection("playlists").doc("pl_1");
  await assertSucceeds(
    plRef.set({
      title: "Android Talks",
      description: "Best Compose sessions",
      videoIds: ["dQw4w9WgXcQ"],
      updatedAt: pastDate(),
    })
  );
  await assertSucceeds(
    plRef.update({
      videoIds: ["dQw4w9WgXcQ", "vid_2"],
      updatedAt: pastDate(500),
    })
  );
  await assertSucceeds(aliceDb.collection("users").doc(ALICE_UID).collection("playlists").get());

  // Search history create & list
  await assertSucceeds(
    aliceDb.collection("users").doc(ALICE_UID).collection("search_history").doc("q_1").set({
      query: "jetpack compose animations",
      timestamp: pastDate(),
    })
  );
  await assertSucceeds(aliceDb.collection("users").doc(ALICE_UID).collection("search_history").get());

  // Signals create succeeds; update rejected (append-only log)
  const sigRef = aliceDb.collection("users").doc(ALICE_UID).collection("signals").doc("sig_1");
  await assertSucceeds(
    sigRef.set({
      type: "not_interested",
      videoId: "vid_spam",
      channel: "SpamChannel",
      tags: ["Gaming"],
      timestamp: pastDate(),
    })
  );
  await assertFails(sigRef.update({ type: "quick_skip", timestamp: pastDate() }));

  // Reject invalid signal type
  await assertFails(
    aliceDb.collection("users").doc(ALICE_UID).collection("signals").doc("sig_bad").set({
      type: "invalid_signal",
      videoId: "vid_1",
      timestamp: pastDate(),
    })
  );

  // Cross-user access denied on all three
  await assertFails(bobDb.collection("users").doc(ALICE_UID).collection("playlists").get());
  await assertFails(bobDb.collection("users").doc(ALICE_UID).collection("search_history").get());
  await assertFails(bobDb.collection("users").doc(ALICE_UID).collection("signals").get());
});
