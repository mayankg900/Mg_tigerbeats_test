const {
  initializeTestEnvironment,
  assertFails,
  assertSucceeds,
} = require("@firebase/rules-unit-testing");
const { test, before, after, beforeEach } = require("node:test");
const fs = require("node:fs");

let testEnv;
const PROJECT_ID = process.env.GCP_PROJECT || "demo-no-project";
const ALICE_UID = "alice_123";
const BOB_UID = "bob_456";

const [emulatorHost, emulatorPortStr] = (
  process.env.FIRESTORE_EMULATOR_HOST || "127.0.0.1:8085"
).split(":");
const emulatorPort = parseInt(emulatorPortStr, 10);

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

// --- 1. UNAUTHENTICATED ACCESS DENIAL ---

test("Unauthenticated user cannot read or write profiles, backups, or presets", async () => {
  const unauthDb = testEnv.unauthenticatedContext().firestore();
  const now = new Date(Date.now() - 1000);

  await assertFails(unauthDb.collection("users").doc(ALICE_UID).get());
  await assertFails(unauthDb.collection("users").get());
  await assertFails(
    unauthDb.collection("users").doc(ALICE_UID).set({
      userId: ALICE_UID,
      displayName: "Unauthorized",
      activeTheme: "obsidian-fury",
      listeningProfile: "armaco_cinema",
      createdAt: now,
      updatedAt: now,
    })
  );
  await assertFails(
    unauthDb.collection("users").doc(ALICE_UID).collection("backups").get()
  );
  await assertFails(
    unauthDb.collection("users").doc(ALICE_UID).collection("presets").get()
  );
});

// --- 2. USER PROFILE CREATE, PARTIAL UPDATE, SHADOW UPDATE & PII ISOLATION ---

test("Authenticated owner can create and partially update /users/{uid}; invalid/shadow writes fail", async () => {
  const aliceDb = testEnv.authenticatedContext(ALICE_UID).firestore();
  const created = new Date(Date.now() - 10000);

  // Mirror Kotlin upsertUserProfile() create payload (optional email/photoUrl omitted or valid)
  await assertSucceeds(
    aliceDb.collection("users").doc(ALICE_UID).set({
      userId: ALICE_UID,
      displayName: "Mayank Gaur",
      email: "mayank@example.com",
      photoUrl: "https://example.com/avatar.png",
      activeTheme: "obsidian-fury",
      listeningProfile: "armaco_cinema",
      createdAt: created,
      updatedAt: created,
    })
  );

  // Owner get succeeds; collection list on /users must fail (PII isolation)
  await assertSucceeds(aliceDb.collection("users").doc(ALICE_UID).get());
  await assertFails(aliceDb.collection("users").get());

  // Mirror Kotlin upsertUserProfile() partial update (preserves createdAt and userId)
  await assertSucceeds(
    aliceDb.collection("users").doc(ALICE_UID).update({
      displayName: "Mayank MG",
      activeTheme: "dark",
      listeningProfile: "vocal_studio",
      updatedAt: new Date(Date.now() - 1000),
    })
  );

  // Reject immutable createdAt mutation
  await assertFails(
    aliceDb.collection("users").doc(ALICE_UID).update({
      createdAt: new Date(Date.now() - 500),
      updatedAt: new Date(Date.now() - 500),
    })
  );

  // Shadow update test: reject ghost field injection (isAdmin / role)
  await assertFails(
    aliceDb.collection("users").doc(ALICE_UID).update({
      isAdmin: true,
      updatedAt: new Date(Date.now() - 500),
    })
  );

  // Reject tampered future timestamp
  await assertFails(
    aliceDb.collection("users").doc(ALICE_UID).update({
      displayName: "Future",
      updatedAt: new Date(Date.now() + 60000),
    })
  );
});

// --- 3. CLOUD BACKUPS CREATE, UPDATE, LIST & BOUNDS ---

test("Authenticated owner can create, update, list, and delete /users/{uid}/backups/primary", async () => {
  const aliceDb = testEnv.authenticatedContext(ALICE_UID).firestore();
  const created = new Date(Date.now() - 10000);

  // Empty subcollection list must succeed (proves allow list does not touch existing())
  await assertSucceeds(
    aliceDb.collection("users").doc(ALICE_UID).collection("backups").get()
  );

  // Mirror Kotlin saveCloudBackup() create payload (NO @DocumentId `id` field)
  await assertSucceeds(
    aliceDb
      .collection("users")
      .doc(ALICE_UID)
      .collection("backups")
      .doc("primary")
      .set({
        userId: ALICE_UID,
        title: "TigerBeats Cloud Sync",
        activeTheme: "obsidian-fury",
        listeningProfile: "armaco_cinema",
        favoriteCount: 12,
        playlistCount: 3,
        payload: '{"format":"tigerbeats-unified-backup","version":1}',
        createdAt: created,
        updatedAt: created,
      })
  );

  // Mirror Kotlin saveCloudBackup() partial update
  await assertSucceeds(
    aliceDb
      .collection("users")
      .doc(ALICE_UID)
      .collection("backups")
      .doc("primary")
      .update({
        title: "TigerBeats Cloud Sync",
        activeTheme: "dark",
        listeningProfile: "spatial_8d",
        favoriteCount: 14,
        playlistCount: 4,
        payload: '{"format":"tigerbeats-unified-backup","version":1,"updated":true}',
        updatedAt: new Date(Date.now() - 1000),
      })
  );

  // Reject forbidden @DocumentId `id` key on fresh create
  await assertFails(
    aliceDb
      .collection("users")
      .doc(ALICE_UID)
      .collection("backups")
      .doc("bad_id_key")
      .set({
        id: "bad_id_key",
        userId: ALICE_UID,
        title: "Invalid",
        activeTheme: "dark",
        listeningProfile: "original",
        favoriteCount: 0,
        playlistCount: 0,
        payload: "{}",
        createdAt: created,
        updatedAt: created,
      })
  );

  // Reject out-of-bounds favoriteCount
  await assertFails(
    aliceDb
      .collection("users")
      .doc(ALICE_UID)
      .collection("backups")
      .doc("primary")
      .update({
        favoriteCount: -5,
        updatedAt: new Date(Date.now() - 1000),
      })
  );

  await assertSucceeds(
    aliceDb
      .collection("users")
      .doc(ALICE_UID)
      .collection("backups")
      .doc("primary")
      .delete()
  );
});

// --- 4. CUSTOM DSP PRESETS CREATE, UPDATE, LIST & DELETE ---

test("Authenticated owner can manage /users/{uid}/presets/{presetId} with strict numeric bounds", async () => {
  const aliceDb = testEnv.authenticatedContext(ALICE_UID).firestore();
  const created = new Date(Date.now() - 10000);

  await assertSucceeds(
    aliceDb
      .collection("users")
      .doc(ALICE_UID)
      .collection("presets")
      .doc("armaco_night")
      .set({
        userId: ALICE_UID,
        name: "Armaco Night Drive",
        profileId: "armaco_cinema",
        bass: 350,
        treble: 220,
        spatial: 920,
        createdAt: created,
        updatedAt: created,
      })
  );

  await assertSucceeds(
    aliceDb.collection("users").doc(ALICE_UID).collection("presets").get()
  );

  // Reject out-of-bounds spatial (> 1000)
  await assertFails(
    aliceDb
      .collection("users")
      .doc(ALICE_UID)
      .collection("presets")
      .doc("armaco_night")
      .update({
        spatial: 1500,
        updatedAt: new Date(Date.now() - 1000),
      })
  );

  await assertSucceeds(
    aliceDb
      .collection("users")
      .doc(ALICE_UID)
      .collection("presets")
      .doc("armaco_night")
      .delete()
  );
});

// --- 5. CROSS-USER ISOLATION & IDENTITY SPOOFING ---

test("Authenticated user cannot read, list, or mutate another user's data", async () => {
  const created = new Date(Date.now() - 10000);
  await testEnv.withSecurityRulesDisabled(async (context) => {
    const adminDb = context.firestore();
    await adminDb.collection("users").doc(BOB_UID).set({
      userId: BOB_UID,
      displayName: "Bob",
      email: "bob@example.com",
      activeTheme: "dark",
      listeningProfile: "original",
      createdAt: created,
      updatedAt: created,
    });
    await adminDb
      .collection("users")
      .doc(BOB_UID)
      .collection("backups")
      .doc("primary")
      .set({
        userId: BOB_UID,
        title: "Bob Backup",
        activeTheme: "dark",
        listeningProfile: "original",
        favoriteCount: 2,
        playlistCount: 1,
        payload: "{}",
        createdAt: created,
        updatedAt: created,
      });
  });

  const aliceDb = testEnv.authenticatedContext(ALICE_UID).firestore();
  await assertFails(aliceDb.collection("users").doc(BOB_UID).get());
  await assertFails(
    aliceDb.collection("users").doc(BOB_UID).collection("backups").get()
  );
  await assertFails(
    aliceDb
      .collection("users")
      .doc(BOB_UID)
      .collection("backups")
      .doc("primary")
      .get()
  );
  await assertFails(
    aliceDb
      .collection("users")
      .doc(BOB_UID)
      .collection("backups")
      .doc("primary")
      .update({ title: "Hijacked", updatedAt: new Date(Date.now() - 1000) })
  );
  // Identity spoofing under own path
  await assertFails(
    aliceDb
      .collection("users")
      .doc(ALICE_UID)
      .collection("backups")
      .doc("spoof")
      .set({
        userId: BOB_UID,
        title: "Spoofed",
        activeTheme: "dark",
        listeningProfile: "original",
        favoriteCount: 0,
        playlistCount: 0,
        payload: "{}",
        createdAt: created,
        updatedAt: created,
      })
  );
});
