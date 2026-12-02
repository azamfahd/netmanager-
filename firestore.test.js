const {
  initializeTestEnvironment,
  assertFails,
  assertSucceeds,
} = require("@firebase/rules-unit-testing");
const { test, before, after, beforeEach } = require("node:test");
const fs = require("node:fs");

let testEnv;
const PROJECT_ID = process.env.GCP_PROJECT || "demo-no-project";
const ALICE_UID = "alice_netmgr_123";
const BOB_UID = "bob_netmgr_456";

const [emulatorHost, emulatorPortStr] = (process.env.FIRESTORE_EMULATOR_HOST || "127.0.0.1:8085").split(":");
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

test("Unauthenticated user cannot read or write any NetManager collection", async () => {
  const unauthDb = testEnv.unauthenticatedContext().firestore();
  const past = new Date(Date.now() - 1000);

  await assertFails(unauthDb.collection("users").doc(ALICE_UID).collection("saved_routers").get());
  await assertFails(
    unauthDb.collection("users").doc(ALICE_UID).collection("saved_routers").doc("r_192_168_88_1").set({
      userId: ALICE_UID,
      localId: 1,
      name: "Main Router",
      ipAddress: "192.168.88.1",
      port: 80,
      username: "admin",
      useHttps: false,
      lastConnectedTime: 1000,
      createdAt: past,
      updatedAt: past,
    })
  );
  await assertFails(unauthDb.collection("users").doc(ALICE_UID).collection("monthly_profits").get());
});

test("Cross-user isolation: Bob cannot read, create, update, or delete Alice's records", async () => {
  const past = new Date(Date.now() - 5000);
  await testEnv.withSecurityRulesDisabled(async (ctx) => {
    const db = ctx.firestore();
    await db.collection("users").doc(ALICE_UID).collection("pos_agents").doc("agent_1").set({
      userId: ALICE_UID,
      localId: 1,
      name: "موزع 1",
      phone: "0500000000",
      location: "الرياض",
      discountPercent: 15,
      notes: "",
      localCreatedAt: 1000,
      createdAt: past,
      updatedAt: past,
    });
  });

  const bobDb = testEnv.authenticatedContext(BOB_UID).firestore();
  await assertFails(bobDb.collection("users").doc(ALICE_UID).collection("pos_agents").get());
  await assertFails(bobDb.collection("users").doc(ALICE_UID).collection("pos_agents").doc("agent_1").get());
  await assertFails(
    bobDb.collection("users").doc(ALICE_UID).collection("pos_agents").doc("agent_1").update({
      name: "Hijacked",
      updatedAt: new Date(Date.now() - 1000),
    })
  );
  await assertFails(bobDb.collection("users").doc(ALICE_UID).collection("pos_agents").doc("agent_1").delete());
  await assertFails(
    bobDb.collection("users").doc(BOB_UID).collection("pos_agents").doc("agent_2").set({
      userId: ALICE_UID,
      localId: 2,
      name: "Spoofed",
      phone: "",
      location: "",
      discountPercent: 10,
      notes: "",
      localCreatedAt: 1000,
      createdAt: past,
      updatedAt: past,
    })
  );
});

test("Owner can list empty subcollections and CRUD profile, saved_routers, pos_agents, pos_payments, pos_card_assignments, package_pricing, batch_history", async () => {
  const aliceDb = testEnv.authenticatedContext(ALICE_UID).firestore();
  const created = new Date(Date.now() - 10000);
  const updated = new Date(Date.now() - 1000);

  // Empty list queries succeed
  await assertSucceeds(aliceDb.collection("users").doc(ALICE_UID).collection("saved_routers").get());
  await assertSucceeds(aliceDb.collection("users").doc(ALICE_UID).collection("pos_agents").get());
  await assertSucceeds(aliceDb.collection("users").doc(ALICE_UID).collection("pos_payments").get());
  await assertSucceeds(aliceDb.collection("users").doc(ALICE_UID).collection("pos_card_assignments").get());
  await assertSucceeds(aliceDb.collection("users").doc(ALICE_UID).collection("package_pricing").get());
  await assertSucceeds(aliceDb.collection("users").doc(ALICE_UID).collection("batch_history").get());
  await assertSucceeds(aliceDb.collection("users").doc(ALICE_UID).collection("monthly_profits").get());

  // Profile
  const profileRef = aliceDb.collection("users").doc(ALICE_UID).collection("profile").doc("account");
  await assertSucceeds(profileRef.set({
    userId: ALICE_UID,
    email: "azamfahd25@gmail.com",
    displayName: "Azam",
    lastSyncAt: 1700000000000,
    createdAt: created,
    updatedAt: created,
  }));
  await assertSucceeds(profileRef.update({
    email: "azamfahd25@gmail.com",
    displayName: "Azam Fahd",
    lastSyncAt: 1700000005000,
    updatedAt: updated,
  }));

  // Saved Router (without optional password, then with password)
  const routerRef = aliceDb.collection("users").doc(ALICE_UID).collection("saved_routers").doc("r_192_168_88_1");
  await assertSucceeds(routerRef.set({
    userId: ALICE_UID,
    localId: 1,
    name: "Core MikroTik",
    ipAddress: "192.168.88.1",
    port: 8728,
    username: "admin",
    useHttps: false,
    lastConnectedTime: 1700000000000,
    createdAt: created,
    updatedAt: created,
  }));
  await assertSucceeds(routerRef.update({
    localId: 1,
    name: "Core MikroTik v7",
    ipAddress: "192.168.88.1",
    port: 8729,
    username: "admin",
    password: "secret",
    useHttps: true,
    lastConnectedTime: 1700000005000,
    updatedAt: updated,
  }));

  // POS Agent, Payment, Card Assignment
  const agentRef = aliceDb.collection("users").doc(ALICE_UID).collection("pos_agents").doc("agent_1");
  await assertSucceeds(agentRef.set({
    userId: ALICE_UID,
    localId: 1,
    name: "نقطة الشمال",
    phone: "0551234567",
    location: "حي النور",
    discountPercent: 15.0,
    notes: "وكيل معتمد",
    localCreatedAt: 1700000000000,
    createdAt: created,
    updatedAt: created,
  }));

  const payRef = aliceDb.collection("users").doc(ALICE_UID).collection("pos_payments").doc("pay_1");
  await assertSucceeds(payRef.set({
    userId: ALICE_UID,
    localId: 1,
    agentLocalId: 1,
    agentName: "نقطة الشمال",
    amount: 250.0,
    paymentDate: 1700000000000,
    paymentNote: "دفعة أولى",
    createdAt: created,
    updatedAt: created,
  }));

  const asgRef = aliceDb.collection("users").doc(ALICE_UID).collection("pos_card_assignments").doc("asg_1_card101");
  await assertSucceeds(asgRef.set({
    userId: ALICE_UID,
    localId: 1,
    agentLocalId: 1,
    agentName: "نقطة الشمال",
    cardName: "card101",
    batchId: "batch_1",
    profileName: "1GB_Daily",
    priceAmount: 10.0,
    discountPercent: 15.0,
    assignedAt: 1700000000000,
    sold: false,
    soldAt: 0,
    createdAt: created,
    updatedAt: created,
  }));
  await assertSucceeds(asgRef.update({
    localId: 1,
    agentLocalId: 1,
    agentName: "نقطة الشمال",
    cardName: "card101",
    batchId: "batch_1",
    profileName: "1GB_Daily",
    priceAmount: 10.0,
    discountPercent: 15.0,
    assignedAt: 1700000000000,
    sold: true,
    soldAt: 1700000009000,
    updatedAt: updated,
  }));

  // Package Pricing & Batch History
  const pricingRef = aliceDb.collection("users").doc(ALICE_UID).collection("package_pricing").doc("1GB_Daily");
  await assertSucceeds(pricingRef.set({
    userId: ALICE_UID,
    profileName: "1GB_Daily",
    costPrice: 5.0,
    salePrice: 10.0,
    localUpdatedAt: 1700000000000,
    createdAt: created,
    updatedAt: created,
  }));

  const batchRef = aliceDb.collection("users").doc(ALICE_UID).collection("batch_history").doc("batch_1");
  await assertSucceeds(batchRef.set({
    userId: ALICE_UID,
    batchId: "batch_1",
    name: "دفعة الصباح",
    profileName: "1GB_Daily",
    cardCount: 100,
    price: "10",
    localCreatedAt: 1700000000000,
    createdAt: created,
    updatedAt: created,
  }));
});

test("Monthly profits create, partial update, immutable field guard, and ghost field rejection", async () => {
  const aliceDb = testEnv.authenticatedContext(ALICE_UID).firestore();
  const created = new Date(Date.now() - 10000);
  const updated = new Date(Date.now() - 1000);
  const monthRef = aliceDb.collection("users").doc(ALICE_UID).collection("monthly_profits").doc("2026-12");

  await assertSucceeds(monthRef.set({
    userId: ALICE_UID,
    monthKey: "2026-12",
    monthNameAr: "ديسمبر 2026",
    year: 2026,
    month: 12,
    yearMonthSerial: 2026 * 12 + 12,
    totalRevenue: 1500.0,
    totalCost: 500.0,
    netProfit: 1000.0,
    soldCardsCount: 150,
    totalCardsCount: 200,
    topSellingProfile: "1GB_Daily",
    totalBytesConsumed: 5368709120,
    packageBreakdown: [
      {
        packageName: "1GB_Daily",
        cardsSold: 150,
        totalRevenue: 1500.0,
        netProfit: 1000.0,
        sharePercentage: 100.0,
      },
    ],
    createdAt: created,
    updatedAt: created,
  }));

  // Valid partial update
  await assertSucceeds(monthRef.update({
    monthNameAr: "ديسمبر 2026",
    totalRevenue: 1800.0,
    totalCost: 600.0,
    netProfit: 1200.0,
    soldCardsCount: 180,
    totalCardsCount: 200,
    topSellingProfile: "1GB_Daily",
    totalBytesConsumed: 6000000000,
    packageBreakdown: [
      {
        packageName: "1GB_Daily",
        cardsSold: 180,
        totalRevenue: 1800.0,
        netProfit: 1200.0,
        sharePercentage: 100.0,
      },
    ],
    updatedAt: updated,
  }));

  // Reject mutating createdAt or year
  await assertFails(monthRef.update({
    createdAt: updated,
    updatedAt: updated,
  }));
  await assertFails(monthRef.update({
    year: 2025,
    updatedAt: updated,
  }));

  // Reject ghost field / @DocumentId id injection
  await assertFails(
    aliceDb.collection("users").doc(ALICE_UID).collection("monthly_profits").doc("2026-11").set({
      id: "2026-11",
      userId: ALICE_UID,
      monthKey: "2026-11",
      monthNameAr: "نوفمبر 2026",
      year: 2026,
      month: 11,
      yearMonthSerial: 2026 * 12 + 11,
      totalRevenue: 100.0,
      totalCost: 50.0,
      netProfit: 50.0,
      soldCardsCount: 10,
      totalCardsCount: 10,
      topSellingProfile: "1GB_Daily",
      totalBytesConsumed: 1000,
      packageBreakdown: [],
      createdAt: created,
      updatedAt: created,
    })
  );

  // Reject future timestamp (> request.time)
  await assertFails(
    aliceDb.collection("users").doc(ALICE_UID).collection("monthly_profits").doc("2026-10").set({
      userId: ALICE_UID,
      monthKey: "2026-10",
      monthNameAr: "أكتوبر 2026",
      year: 2026,
      month: 10,
      yearMonthSerial: 2026 * 12 + 10,
      totalRevenue: 100.0,
      totalCost: 50.0,
      netProfit: 50.0,
      soldCardsCount: 10,
      totalCardsCount: 10,
      topSellingProfile: "1GB_Daily",
      totalBytesConsumed: 1000,
      packageBreakdown: [],
      createdAt: new Date(Date.now() + 60000),
      updatedAt: new Date(Date.now() + 60000),
    })
  );
});

test("Subscriptions: user 3-day trial init, request submission, anti-tamper guards, and verified owner admin controls", async () => {
  const unauthDb = testEnv.unauthenticatedContext().firestore();
  const aliceDb = testEnv.authenticatedContext(ALICE_UID, {
    email: "alice@example.com",
    email_verified: true,
  }).firestore();
  const bobDb = testEnv.authenticatedContext(BOB_UID, {
    email: "bob@example.com",
    email_verified: true,
  }).firestore();
  const spoofedAdminDb = testEnv.authenticatedContext("spoof_uid", {
    email: "azamfahd25@gmail.com",
    email_verified: false,
  }).firestore();
  const ownerAdminDb = testEnv.authenticatedContext("owner_uid", {
    email: "azamfahd25@gmail.com",
    email_verified: true,
  }).firestore();

  const past = new Date(Date.now() - 5000);
  const nowMinus = new Date(Date.now() - 1000);
  const futureExpiry = new Date(Date.now() + 30 * 24 * 60 * 60 * 1000);

  // Unauthenticated denied
  await assertFails(unauthDb.collection("subscriptions").doc(ALICE_UID).get());
  await assertFails(unauthDb.collection("subscriptions").get());

  // User cannot forge ACTIVE subscription on create
  await assertFails(
    aliceDb.collection("subscriptions").doc(ALICE_UID).set({
      userId: ALICE_UID,
      email: "alice@example.com",
      displayName: "Alice",
      licenseStatus: "ACTIVE",
      trialStartedAt: past,
      trialDays: 3,
      approvedPlanDays: 365,
      approvedPlanLabel: "سنة كاملة",
      requestStatus: "APPROVED",
      requestedPlanKey: "YEAR_1",
      requestedDays: 365,
      requestedPlanLabel: "سنة كاملة",
      contactPhone: "",
      requestNote: "",
      adminNote: "",
      approvedByEmail: "alice@example.com",
      createdAt: past,
      updatedAt: past,
    })
  );

  // Valid initial 3-day TRIAL creation by Alice
  const aliceSubRef = aliceDb.collection("subscriptions").doc(ALICE_UID);
  await assertSucceeds(
    aliceSubRef.set({
      userId: ALICE_UID,
      email: "alice@example.com",
      displayName: "Alice",
      licenseStatus: "TRIAL",
      trialStartedAt: past,
      trialDays: 3,
      approvedPlanDays: 0,
      approvedPlanLabel: "",
      requestStatus: "NONE",
      requestedPlanKey: "",
      requestedDays: 0,
      requestedPlanLabel: "",
      contactPhone: "",
      requestNote: "",
      adminNote: "",
      approvedByEmail: "",
      createdAt: past,
      updatedAt: past,
    })
  );

  // Alice can read her own doc & refresh updatedAt heartbeat
  await assertSucceeds(aliceSubRef.get());
  await assertSucceeds(
    aliceSubRef.update({
      email: "alice@example.com",
      displayName: "Alice Net",
      updatedAt: nowMinus,
    })
  );

  // Alice can submit an activation request (PENDING)
  await assertSucceeds(
    aliceSubRef.update({
      email: "alice@example.com",
      displayName: "Alice Net",
      requestStatus: "PENDING",
      requestedPlanKey: "MONTH_1",
      requestedDays: 30,
      requestedPlanLabel: "شهر واحد (30 يوم)",
      contactPhone: "777000111",
      requestNote: "تم التحويل عبر الكريمي",
      requestedAt: nowMinus,
      updatedAt: nowMinus,
    })
  );

  // Alice CANNOT approve herself, alter trialStartedAt, extend trialDays, or delete doc to restart trial
  await assertFails(
    aliceSubRef.update({
      licenseStatus: "ACTIVE",
      subscriptionExpiresAt: futureExpiry,
      updatedAt: nowMinus,
    })
  );
  await assertFails(
    aliceSubRef.update({
      trialDays: 30,
      updatedAt: nowMinus,
    })
  );
  await assertFails(aliceSubRef.delete());

  // Cross-user isolation & non-admin list denial
  await assertFails(bobDb.collection("subscriptions").doc(ALICE_UID).get());
  await assertFails(bobDb.collection("subscriptions").get());
  await assertFails(aliceDb.collection("subscriptions").get());

  // Spoofed unverified admin email MUST fail
  await assertFails(spoofedAdminDb.collection("subscriptions").get());
  await assertFails(
    spoofedAdminDb.collection("subscriptions").doc(ALICE_UID).update({
      licenseStatus: "ACTIVE",
      updatedAt: nowMinus,
    })
  );

  // Verified owner admin CAN list all subscriptions, approve, extend, and suspend
  await assertSucceeds(ownerAdminDb.collection("subscriptions").get());
  await assertSucceeds(
    ownerAdminDb.collection("subscriptions").doc(ALICE_UID).update({
      licenseStatus: "ACTIVE",
      subscriptionStartedAt: nowMinus,
      subscriptionExpiresAt: futureExpiry,
      approvedPlanDays: 30,
      approvedPlanLabel: "شهر واحد (30 يوم)",
      requestStatus: "APPROVED",
      adminNote: "تم التفعيل بنجاح",
      approvedByEmail: "azamfahd25@gmail.com",
      approvedAt: nowMinus,
      updatedAt: nowMinus,
    })
  );
  await assertSucceeds(
    ownerAdminDb.collection("subscriptions").doc(ALICE_UID).update({
      licenseStatus: "SUSPENDED",
      adminNote: "إيقاف مؤقت",
      updatedAt: new Date(Date.now() - 500),
    })
  );
});
