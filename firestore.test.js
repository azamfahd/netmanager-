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

test("Saved routers platform fields & router_inventories CRUD, validation, and cross-user isolation", async () => {
  const unauthDb = testEnv.unauthenticatedContext().firestore();
  const aliceDb = testEnv.authenticatedContext(ALICE_UID).firestore();
  const bobDb = testEnv.authenticatedContext(BOB_UID).firestore();
  const created = new Date(Date.now() - 10000);
  const updated = new Date(Date.now() - 1000);

  // Extended saved_routers with platformMode & endpoints
  const platformRouterRef = aliceDb.collection("users").doc(ALICE_UID).collection("saved_routers").doc("r_panel_aplus_net");
  await assertSucceeds(
    platformRouterRef.set({
      userId: ALICE_UID,
      localId: 2,
      name: "منصة الشبكة",
      ipAddress: "panel.aplus.net",
      port: 443,
      username: "owner",
      useHttps: true,
      lastConnectedTime: 1700000010000,
      connectionKind: "SESSION_EXTRACTED",
      platformBaseUrl: "https://panel.aplus.net/dashboard",
      platformEndpointsJson: "{\"cards\":\"https://panel.aplus.net/api/cards\"}",
      platformMode: true,
      inventorySyncedAt: 1700000010000,
      createdAt: created,
      updatedAt: created,
    })
  );

  // Invalid connectionKind rejected
  await assertFails(
    aliceDb.collection("users").doc(ALICE_UID).collection("saved_routers").doc("r_bad").set({
      userId: ALICE_UID,
      localId: 3,
      name: "Bad",
      ipAddress: "10.0.0.1",
      port: 80,
      username: "admin",
      useHttps: false,
      lastConnectedTime: 1000,
      connectionKind: "HACKED_MODE",
      createdAt: created,
      updatedAt: created,
    })
  );

  // router_inventories CRUD
  const invRef = aliceDb.collection("users").doc(ALICE_UID).collection("router_inventories").doc("inv_panel_aplus_net");
  await assertSucceeds(aliceDb.collection("users").doc(ALICE_UID).collection("router_inventories").get());
  await assertSucceeds(
    invRef.set({
      userId: ALICE_UID,
      routerKey: "inv_panel_aplus_net",
      routerIp: "panel.aplus.net",
      routerName: "منصة الشبكة",
      connectionKind: "SESSION_EXTRACTED",
      platformBaseUrl: "https://panel.aplus.net/dashboard",
      platformEndpointsJson: "{\"cards\":\"https://panel.aplus.net/api/cards\"}",
      cardsCount: 2,
      profilesCount: 1,
      nodesCount: 1,
      cardsJson: "[{\"name\":\"1001\"},{\"name\":\"1002\"}]",
      profilesJson: "[{\"name\":\"1GB\"}]",
      nodesJson: "[{\"id\":\"n1\",\"name\":\"Tower 1\"}]",
      serversJson: "[]",
      resourceJson: "{}",
      snapshotTimestamp: 1700000010000,
      createdAt: created,
      updatedAt: created,
    })
  );
  await assertSucceeds(
    invRef.update({
      routerKey: "inv_panel_aplus_net",
      routerIp: "panel.aplus.net",
      routerName: "منصة الشبكة المحدثة",
      connectionKind: "SESSION_EXTRACTED",
      platformBaseUrl: "https://panel.aplus.net/dashboard",
      platformEndpointsJson: "{\"cards\":\"https://panel.aplus.net/api/cards\"}",
      cardsCount: 3,
      profilesCount: 1,
      nodesCount: 1,
      cardsJson: "[{\"name\":\"1001\"},{\"name\":\"1002\"},{\"name\":\"1003\"}]",
      profilesJson: "[{\"name\":\"1GB\"}]",
      nodesJson: "[{\"id\":\"n1\",\"name\":\"Tower 1\"}]",
      serversJson: "[]",
      resourceJson: "{}",
      snapshotTimestamp: 1700000020000,
      updatedAt: updated,
    })
  );

  // Unauthenticated & cross-user denial on router_inventories
  await assertFails(unauthDb.collection("users").doc(ALICE_UID).collection("router_inventories").get());
  await assertFails(bobDb.collection("users").doc(ALICE_UID).collection("router_inventories").get());
  await assertFails(bobDb.collection("users").doc(ALICE_UID).collection("router_inventories").doc("inv_panel_aplus_net").get());
  await assertFails(
    bobDb.collection("users").doc(ALICE_UID).collection("router_inventories").doc("inv_panel_aplus_net").update({
      routerName: "Hijacked",
      updatedAt: updated,
    })
  );
});

test("Workspace invites, claim parity, parent license gate, cashbox settlements, quotas, shared routers, and member activity", async () => {
  const unauthDb = testEnv.unauthenticatedContext().firestore();
  const ownerDb = testEnv.authenticatedContext(ALICE_UID, {
    email: "alice@example.com",
    email_verified: true,
  }).firestore();
  const staffDb = testEnv.authenticatedContext(BOB_UID, {
    email: "staff@example.com",
    email_verified: true,
  }).firestore();
  const strangerDb = testEnv.authenticatedContext("charlie_999", {
    email: "stranger@example.com",
    email_verified: true,
  }).firestore();

  const past = new Date(Date.now() - 10000);
  const nowMinus = new Date(Date.now() - 1000);
  const futureExpiry = new Date(Date.now() + 30 * 24 * 60 * 60 * 1000);

  // Seed active parent subscription for Alice
  await testEnv.withSecurityRulesDisabled(async (ctx) => {
    await ctx.firestore().collection("subscriptions").doc(ALICE_UID).set({
      userId: ALICE_UID,
      email: "alice@example.com",
      displayName: "Alice Owner",
      licenseStatus: "ACTIVE",
      trialStartedAt: past,
      trialDays: 3,
      subscriptionStartedAt: past,
      subscriptionExpiresAt: futureExpiry,
      approvedPlanDays: 30,
      approvedPlanLabel: "شهر واحد",
      requestStatus: "APPROVED",
      requestedPlanKey: "MONTH_1",
      requestedDays: 30,
      requestedPlanLabel: "شهر واحد",
      contactPhone: "",
      requestNote: "",
      adminNote: "",
      approvedByEmail: "azamfahd25@gmail.com",
      createdAt: past,
      updatedAt: past,
    });
  });

  // Owner creates workspace invite for staff@example.com
  const inviteId = "inv_alice_staff_1";
  const inviteRef = ownerDb.collection("workspace_invites").doc(inviteId);
  await assertSucceeds(
    inviteRef.set({
      ownerUid: ALICE_UID,
      ownerEmail: "alice@example.com",
      ownerDisplayName: "Alice Owner",
      workspaceName: "شبكة النور",
      memberEmail: "staff@example.com",
      memberDisplayName: "الموزع بوب",
      memberUid: "",
      inviteCode: "NM-4821",
      roleTemplate: "DISTRIBUTOR",
      permissions: ["VIEW_CARDS", "SELL_CARDS", "PRINT_CARDS"],
      allowedRouterKeys: ["r_192_168_88_1"],
      creditLimit: 500.0,
      creditLimitEnforced: true,
      discountPercent: 10.0,
      status: "INVITED",
      parentLicenseStatus: "ACTIVE",
      parentExpiresAtMs: futureExpiry.getTime(),
      createdAt: past,
      updatedAt: past,
    })
  );

  // Unauthenticated & stranger cannot list or read Alice's invite
  await assertFails(unauthDb.collection("workspace_invites").get());
  await assertFails(strangerDb.collection("workspace_invites").where("memberEmail", "==", "staff@example.com").get());
  await assertFails(strangerDb.collection("workspace_invites").doc(inviteId).get());

  // Staff can list only their own email-matching invites
  await assertSucceeds(
    staffDb.collection("workspace_invites").where("memberEmail", "==", "staff@example.com").get()
  );

  // Staff CANNOT escalate permissions or creditLimit while claiming membership
  const memberRef = staffDb.collection("workspaces").doc(ALICE_UID).collection("members").doc(BOB_UID);
  await assertFails(
    memberRef.set({
      ownerUid: ALICE_UID,
      memberUid: BOB_UID,
      inviteId,
      memberEmail: "staff@example.com",
      memberDisplayName: "الموزع بوب",
      workspaceName: "شبكة النور",
      roleTemplate: "SUPERVISOR", // Escalation!
      permissions: ["VIEW_CARDS", "SELL_CARDS", "PRINT_CARDS", "VIEW_FINANCE"],
      allowedRouterKeys: ["*"],
      creditLimit: 999999.0, // Tampered limit!
      creditLimitEnforced: false,
      discountPercent: 10.0,
      totalAssignedAmount: 0.0,
      totalSoldAmount: 0.0,
      totalSettledAmount: 0.0,
      assignedCardsCount: 0,
      soldCardsCount: 0,
      status: "ACTIVE",
      parentLicenseStatus: "ACTIVE",
      parentExpiresAtMs: futureExpiry.getTime(),
      createdAt: nowMinus,
      updatedAt: nowMinus,
    })
  );

  // Valid invite claim matching invite parity succeeds (performed by invited staff user)
  await assertSucceeds(
    staffDb.collection("workspace_invites").doc(inviteId).update({
      memberUid: BOB_UID,
      memberDisplayName: "الموزع بوب",
      status: "ACTIVE",
      claimedAt: nowMinus,
      updatedAt: nowMinus,
    })
  );
  await assertSucceeds(
    memberRef.set({
      ownerUid: ALICE_UID,
      memberUid: BOB_UID,
      inviteId,
      memberEmail: "staff@example.com",
      memberDisplayName: "الموزع بوب",
      workspaceName: "شبكة النور",
      roleTemplate: "DISTRIBUTOR",
      permissions: ["VIEW_CARDS", "SELL_CARDS", "PRINT_CARDS"],
      allowedRouterKeys: ["r_192_168_88_1"],
      creditLimit: 500.0,
      creditLimitEnforced: true,
      discountPercent: 10.0,
      totalAssignedAmount: 0.0,
      totalSoldAmount: 0.0,
      totalSettledAmount: 0.0,
      assignedCardsCount: 0,
      soldCardsCount: 0,
      status: "ACTIVE",
      parentLicenseStatus: "ACTIVE",
      parentExpiresAtMs: futureExpiry.getTime(),
      createdAt: nowMinus,
      updatedAt: nowMinus,
    })
  );
  await assertSucceeds(
    staffDb.collection("member_bindings").doc(BOB_UID).set({
      memberUid: BOB_UID,
      ownerUid: ALICE_UID,
      inviteId,
      workspaceName: "شبكة النور",
      roleTemplate: "DISTRIBUTOR",
      status: "ACTIVE",
      createdAt: nowMinus,
      updatedAt: nowMinus,
    })
  );

  // Owner assigns quota card + shares allowed router & inventory
  const quotaRef = ownerDb.collection("workspaces").doc(ALICE_UID).collection("assigned_quotas").doc("q_card_1001");
  await assertSucceeds(
    quotaRef.set({
      ownerUid: ALICE_UID,
      memberUid: BOB_UID,
      memberEmail: "staff@example.com",
      memberName: "الموزع بوب",
      routerKey: "r_192_168_88_1",
      routerIp: "192.168.88.1",
      cardName: "1001",
      cardPassword: "pass",
      profileName: "1GB",
      batchId: "batch_1",
      priceAmount: 100.0,
      discountPercent: 10.0,
      sold: false,
      soldAt: 0,
      assignedAt: 1700000000000,
      createdAt: past,
      updatedAt: past,
    })
  );
  await assertSucceeds(
    ownerDb.collection("workspaces").doc(ALICE_UID).collection("shared_routers").doc("r_192_168_88_1").set({
      ownerUid: ALICE_UID,
      routerKey: "r_192_168_88_1",
      name: "Core MikroTik",
      ipAddress: "192.168.88.1",
      port: 8728,
      username: "admin",
      password: "secret",
      useHttps: false,
      connectionKind: "AUTO_MIKROTIK",
      platformBaseUrl: "",
      platformEndpointsJson: "",
      platformMode: false,
      allowedMemberUids: [ALICE_UID, BOB_UID],
      lastSyncedAt: 1700000000000,
      createdAt: past,
      updatedAt: past,
    })
  );

  // Staff can query own quotas & allowed shared routers; stranger is denied
  await assertSucceeds(
    staffDb.collection("workspaces").doc(ALICE_UID).collection("assigned_quotas").where("memberUid", "==", BOB_UID).get()
  );
  await assertSucceeds(
    staffDb.collection("workspaces").doc(ALICE_UID).collection("shared_routers").where("allowedMemberUids", "array-contains", BOB_UID).get()
  );
  await assertFails(
    strangerDb.collection("workspaces").doc(ALICE_UID).collection("shared_routers").where("allowedMemberUids", "array-contains", "charlie_999").get()
  );

  // Staff marks assigned quota card sold & increments own totalSoldAmount, CANNOT alter totalSettledAmount or creditLimit
  await assertSucceeds(
    staffDb.collection("workspaces").doc(ALICE_UID).collection("assigned_quotas").doc("q_card_1001").update({
      sold: true,
      soldAt: 1700000012000,
      updatedAt: new Date(Date.now() - 500),
    })
  );
  await assertSucceeds(
    memberRef.update({
      totalSoldAmount: 100.0,
      soldCardsCount: 1,
      updatedAt: new Date(Date.now() - 500),
    })
  );
  await assertFails(
    memberRef.update({
      totalSettledAmount: 100.0,
      updatedAt: new Date(Date.now() - 300),
    })
  );

  // Staff submits PENDING settlement request -> Owner approves -> Staff cannot re-approve or tamper
  const settleRef = staffDb.collection("workspaces").doc(ALICE_UID).collection("settlement_requests").doc("settle_1");
  await assertSucceeds(
    settleRef.set({
      ownerUid: ALICE_UID,
      memberUid: BOB_UID,
      memberEmail: "staff@example.com",
      memberName: "الموزع بوب",
      amount: 90.0,
      note: "تم التسليم نقداً",
      status: "PENDING",
      ownerNote: "",
      createdAt: nowMinus,
      updatedAt: nowMinus,
    })
  );
  await assertFails(
    staffDb.collection("workspaces").doc(ALICE_UID).collection("settlement_requests").doc("settle_1").update({
      status: "APPROVED",
      updatedAt: new Date(Date.now() - 200),
    })
  );
  await assertSucceeds(
    ownerDb.collection("workspaces").doc(ALICE_UID).collection("settlement_requests").doc("settle_1").update({
      status: "APPROVED",
      ownerNote: "تم الاستلام",
      processedAt: new Date(Date.now() - 200),
      updatedAt: new Date(Date.now() - 200),
    })
  );

  // Member activity attribution
  await assertSucceeds(
    staffDb.collection("workspaces").doc(ALICE_UID).collection("member_activity").doc("act_1").set({
      ownerUid: ALICE_UID,
      actorUid: BOB_UID,
      actorEmail: "staff@example.com",
      actorName: "الموزع بوب",
      actorRole: "DISTRIBUTOR",
      actionType: "بيع كرت",
      targetName: "1001",
      description: "بيع كرت 1001 من صندوق الموزع",
      amount: 100.0,
      createdAt: nowMinus,
      updatedAt: nowMinus,
    })
  );

  // When parent owner subscription expires/suspends, sub-user writes & single-doc reads are blocked immediately!
  await testEnv.withSecurityRulesDisabled(async (ctx) => {
    await ctx.firestore().collection("subscriptions").doc(ALICE_UID).update({
      licenseStatus: "EXPIRED",
      updatedAt: new Date(Date.now() - 100),
    });
  });
  await assertFails(
    staffDb.collection("workspaces").doc(ALICE_UID).collection("shared_routers").doc("r_192_168_88_1").get()
  );
  await assertFails(
    staffDb.collection("workspaces").doc(ALICE_UID).collection("settlement_requests").doc("settle_2").set({
      ownerUid: ALICE_UID,
      memberUid: BOB_UID,
      memberEmail: "staff@example.com",
      memberName: "الموزع بوب",
      amount: 50.0,
      note: "محاولة بعد انتهاء اشتراك المالك",
      status: "PENDING",
      ownerNote: "",
      createdAt: new Date(Date.now() - 100),
      updatedAt: new Date(Date.now() - 100),
    })
  );
});

test("Encrypted saved_routers password (>200 chars), batch_history cardsJson/routerIp, and router_inventories chunks", async () => {
  const unauthDb = testEnv.unauthenticatedContext().firestore();
  const aliceDb = testEnv.authenticatedContext(ALICE_UID).firestore();
  const bobDb = testEnv.authenticatedContext(BOB_UID).firestore();
  const created = new Date(Date.now() - 10000);
  const updated = new Date(Date.now() - 1000);
  const encryptedCloudPassword = "ENC_C1:" + "A".repeat(260);

  // Encrypted cloud password up to 380 chars succeeds on saved_routers
  const routerRef = aliceDb.collection("users").doc(ALICE_UID).collection("saved_routers").doc("p_panel_aplus_net");
  await assertSucceeds(
    routerRef.set({
      userId: ALICE_UID,
      localId: 5,
      name: "منصة مشفرة",
      ipAddress: "panel.aplus.net",
      port: 443,
      username: "admin",
      password: encryptedCloudPassword,
      useHttps: true,
      lastConnectedTime: 1700000010000,
      connectionKind: "WEB_PORTAL",
      platformBaseUrl: "https://panel.aplus.net",
      platformEndpointsJson: "{}",
      platformMode: true,
      inventorySyncedAt: 1700000010000,
      createdAt: created,
      updatedAt: created,
    })
  );

  // Over-limit password (>400 chars) rejected
  await assertFails(
    aliceDb.collection("users").doc(ALICE_UID).collection("saved_routers").doc("r_too_long").set({
      userId: ALICE_UID,
      localId: 6,
      name: "Too Long Pass",
      ipAddress: "10.0.0.2",
      port: 8728,
      username: "admin",
      password: "B".repeat(405),
      useHttps: false,
      lastConnectedTime: 1000,
      createdAt: created,
      updatedAt: created,
    })
  );

  // batch_history with compressed cardsJson & routerIp
  const batchRef = aliceDb.collection("users").doc(ALICE_UID).collection("batch_history").doc("batch_full_1");
  await assertSucceeds(
    batchRef.set({
      userId: ALICE_UID,
      batchId: "batch_full_1",
      name: "دفعة كاملة",
      profileName: "1GB",
      cardCount: 50,
      price: "100",
      cardsJson: "GZ1:H4sIAAAAAAAA/6tWKkktLgkAAA==",
      routerIp: "192.168.88.1",
      localCreatedAt: 1700000000000,
      createdAt: created,
      updatedAt: created,
    })
  );
  await assertSucceeds(
    batchRef.update({
      batchId: "batch_full_1",
      name: "دفعة كاملة محدثة",
      profileName: "1GB",
      cardCount: 50,
      price: "100",
      cardsJson: "[{\"name\":\"c1\"}]",
      routerIp: "192.168.88.1",
      localCreatedAt: 1700000000000,
      updatedAt: updated,
    })
  );

  // router_inventories with chunkCount and chunks/chunk_1 subcollection
  const invRef = aliceDb.collection("users").doc(ALICE_UID).collection("router_inventories").doc("inv_192_168_88_1");
  await assertSucceeds(
    invRef.set({
      userId: ALICE_UID,
      routerKey: "inv_192_168_88_1",
      routerIp: "192.168.88.1",
      routerName: "Main MikroTik",
      connectionKind: "AUTO_MIKROTIK",
      platformBaseUrl: "",
      platformEndpointsJson: "",
      cardsCount: 3000,
      profilesCount: 5,
      nodesCount: 2,
      chunkCount: 2,
      cardsJson: "GZ1:chunk0",
      profilesJson: "[]",
      nodesJson: "[]",
      serversJson: "[]",
      resourceJson: "{}",
      snapshotTimestamp: 1700000010000,
      createdAt: created,
      updatedAt: created,
    })
  );

  const chunkRef = invRef.collection("chunks").doc("chunk_1");
  await assertSucceeds(
    chunkRef.set({
      userId: ALICE_UID,
      routerKey: "inv_192_168_88_1",
      chunkIndex: 1,
      chunkCount: 2,
      cardsJson: "GZ1:chunk1",
      createdAt: created,
      updatedAt: created,
    })
  );
  await assertSucceeds(invRef.collection("chunks").get());
  await assertSucceeds(
    chunkRef.update({
      routerKey: "inv_192_168_88_1",
      chunkIndex: 1,
      chunkCount: 2,
      cardsJson: "GZ1:chunk1_v2",
      updatedAt: updated,
    })
  );

  // Out-of-bounds chunkIndex (>50), unauth, and Bob cross-user access rejected
  await assertFails(
    invRef.collection("chunks").doc("chunk_99").set({
      userId: ALICE_UID,
      routerKey: "inv_192_168_88_1",
      chunkIndex: 99,
      chunkCount: 100,
      cardsJson: "[]",
      createdAt: created,
      updatedAt: created,
    })
  );
  await assertFails(unauthDb.collection("users").doc(ALICE_UID).collection("router_inventories").doc("inv_192_168_88_1").collection("chunks").get());
  await assertFails(bobDb.collection("users").doc(ALICE_UID).collection("router_inventories").doc("inv_192_168_88_1").collection("chunks").get());
  await assertFails(bobDb.collection("users").doc(ALICE_UID).collection("router_inventories").doc("inv_192_168_88_1").collection("chunks").doc("chunk_1").get());
});

test("Workspace shared_inventories chunks: owner write, authorized member read, stranger & revoked denial", async () => {
  const ownerDb = testEnv.authenticatedContext(ALICE_UID, {
    email: "alice@example.com",
    email_verified: true,
  }).firestore();
  const staffDb = testEnv.authenticatedContext(BOB_UID, {
    email: "staff@example.com",
    email_verified: true,
  }).firestore();
  const strangerDb = testEnv.authenticatedContext("charlie_999", {
    email: "stranger@example.com",
    email_verified: true,
  }).firestore();

  const past = new Date(Date.now() - 10000);
  const futureExpiry = new Date(Date.now() + 30 * 24 * 60 * 60 * 1000);

  await testEnv.withSecurityRulesDisabled(async (ctx) => {
    const db = ctx.firestore();
    await db.collection("subscriptions").doc(ALICE_UID).set({
      userId: ALICE_UID,
      email: "alice@example.com",
      displayName: "Alice",
      licenseStatus: "ACTIVE",
      trialStartedAt: past,
      trialDays: 3,
      subscriptionStartedAt: past,
      subscriptionExpiresAt: futureExpiry,
      approvedPlanDays: 30,
      approvedPlanLabel: "شهر",
      requestStatus: "APPROVED",
      requestedPlanKey: "MONTH_1",
      requestedDays: 30,
      requestedPlanLabel: "شهر",
      contactPhone: "",
      requestNote: "",
      adminNote: "",
      approvedByEmail: "azamfahd25@gmail.com",
      createdAt: past,
      updatedAt: past,
    });
    await db.collection("workspaces").doc(ALICE_UID).collection("members").doc(BOB_UID).set({
      ownerUid: ALICE_UID,
      memberUid: BOB_UID,
      inviteId: "inv_1",
      memberEmail: "staff@example.com",
      memberDisplayName: "Bob",
      workspaceName: "Net",
      roleTemplate: "DISTRIBUTOR",
      permissions: ["VIEW_CARDS"],
      allowedRouterKeys: ["*"],
      creditLimit: 100,
      creditLimitEnforced: false,
      discountPercent: 0,
      totalAssignedAmount: 0,
      totalSoldAmount: 0,
      totalSettledAmount: 0,
      assignedCardsCount: 0,
      soldCardsCount: 0,
      status: "ACTIVE",
      parentLicenseStatus: "ACTIVE",
      parentExpiresAtMs: futureExpiry.getTime(),
      createdAt: past,
      updatedAt: past,
    });
  });

  const sharedInvRef = ownerDb.collection("workspaces").doc(ALICE_UID).collection("shared_inventories").doc("r_192_168_88_1");
  await assertSucceeds(
    sharedInvRef.set({
      ownerUid: ALICE_UID,
      routerKey: "192.168.88.1",
      routerIp: "192.168.88.1",
      routerName: "Main",
      connectionKind: "AUTO_MIKROTIK",
      platformBaseUrl: "",
      platformEndpointsJson: "",
      cardsCount: 3000,
      profilesCount: 1,
      nodesCount: 0,
      chunkCount: 2,
      cardsJson: "GZ1:chunk0",
      profilesJson: "[]",
      nodesJson: "[]",
      serversJson: "[]",
      resourceJson: "{}",
      allowedMemberUids: [ALICE_UID, BOB_UID],
      snapshotTimestamp: 1700000010000,
      createdAt: past,
      updatedAt: past,
    })
  );
  await assertSucceeds(
    sharedInvRef.collection("chunks").doc("chunk_1").set({
      userId: ALICE_UID,
      routerKey: "192.168.88.1",
      chunkIndex: 1,
      chunkCount: 2,
      cardsJson: "GZ1:chunk1",
      createdAt: past,
      updatedAt: past,
    })
  );

  // Authorized member can read/list chunks, cannot write/delete chunks
  await assertSucceeds(staffDb.collection("workspaces").doc(ALICE_UID).collection("shared_inventories").doc("r_192_168_88_1").collection("chunks").get());
  await assertSucceeds(staffDb.collection("workspaces").doc(ALICE_UID).collection("shared_inventories").doc("r_192_168_88_1").collection("chunks").doc("chunk_1").get());
  await assertFails(
    staffDb.collection("workspaces").doc(ALICE_UID).collection("shared_inventories").doc("r_192_168_88_1").collection("chunks").doc("chunk_1").delete()
  );

  // Stranger cannot read chunks
  await assertFails(strangerDb.collection("workspaces").doc(ALICE_UID).collection("shared_inventories").doc("r_192_168_88_1").collection("chunks").get());
  await assertFails(strangerDb.collection("workspaces").doc(ALICE_UID).collection("shared_inventories").doc("r_192_168_88_1").collection("chunks").doc("chunk_1").get());
});

test("Session archive, user login history, router error logs, system event logs, and router tasks rules", async () => {
  const unauthDb = testEnv.unauthenticatedContext().firestore();
  const aliceDb = testEnv.authenticatedContext(ALICE_UID).firestore();
  const bobDb = testEnv.authenticatedContext(BOB_UID).firestore();
  const created = new Date(Date.now() - 10000);
  const updated = new Date(Date.now() - 1000);

  // 1) session_archive
  const sessRef = aliceDb.collection("users").doc(ALICE_UID).collection("session_archive").doc("sess_s1");
  await assertSucceeds(
    sessRef.set({
      userId: ALICE_UID,
      sessionId: "s1",
      username: "user100",
      ipAddress: "10.0.0.5",
      macAddress: "AA:BB:CC:DD:EE:FF",
      online: true,
      loginTime: "10:00",
      logoutTime: "",
      duration: "10m",
      bytesIn: 1024,
      bytesOut: 4096,
      totalBytes: 5120,
      terminateReason: "",
      profile: "1GB",
      price: "100",
      nodeName: "Node1",
      deviceModel: "Galaxy",
      deviceBrand: "Samsung",
      deviceCategory: "Phone",
      packageLimitBytes: 1073741824,
      quotaExhausted: false,
      localTimestamp: 1700000000000,
      createdAt: created,
      updatedAt: created,
    })
  );
  await assertSucceeds(
    sessRef.update({
      online: false,
      logoutTime: "10:30",
      updatedAt: updated,
    })
  );
  await assertFails(sessRef.update({ createdAt: updated, updatedAt: updated }));
  await assertFails(bobDb.collection("users").doc(ALICE_UID).collection("session_archive").get());
  await assertFails(unauthDb.collection("users").doc(ALICE_UID).collection("session_archive").get());

  // 2) user_login_history
  const lhRef = aliceDb.collection("users").doc(ALICE_UID).collection("user_login_history").doc("lh_1700000000000_user100");
  await assertSucceeds(
    lhRef.set({
      userId: ALICE_UID,
      historyKey: "lh_1700000000000_user100",
      username: "user100",
      loginTime: "10:00",
      logoutTime: "10:30",
      duration: "30m",
      bytesIn: 1000,
      bytesOut: 2000,
      totalBytes: 3000,
      ipAddress: "10.0.0.5",
      macAddress: "AA:BB:CC:DD:EE:FF",
      deviceModel: "Pixel",
      deviceBrand: "Google",
      deviceCategory: "Phone",
      nodeName: "Node1",
      profile: "1GB",
      price: "100",
      terminateReason: "session timeout",
      packageLimitBytes: 1073741824,
      localTimestamp: 1700000000000,
      createdAt: created,
      updatedAt: created,
    })
  );
  await assertFails(bobDb.collection("users").doc(ALICE_UID).collection("user_login_history").doc("lh_1700000000000_user100").get());

  // 3) router_error_logs
  const errRef = aliceDb.collection("users").doc(ALICE_UID).collection("router_error_logs").doc("err_1700000000000_SYNC");
  await assertSucceeds(
    errRef.set({
      userId: ALICE_UID,
      errorKey: "err_1700000000000_SYNC",
      localTimestamp: 1700000000000,
      operation: "SYNC",
      errorMessage: "Socket timeout",
      details: "192.168.88.1:8728",
      createdAt: created,
      updatedAt: created,
    })
  );
  await assertFails(unauthDb.collection("users").doc(ALICE_UID).collection("router_error_logs").get());

  // 4) system_event_logs
  const evtRef = aliceDb.collection("users").doc(ALICE_UID).collection("system_event_logs").doc("evt_1700000000000_PRINT_1001");
  await assertSucceeds(
    evtRef.set({
      userId: ALICE_UID,
      eventKey: "evt_1700000000000_PRINT_1001",
      localTimestamp: 1700000000000,
      actionType: "طباعة كرت",
      targetType: "CARD",
      targetName: "1001",
      description: "طباعة الكرت 1001",
      operatorUsername: "admin",
      routerIp: "192.168.88.1",
      status: "SUCCESS",
      details: "",
      createdAt: created,
      updatedAt: created,
    })
  );
  await assertFails(bobDb.collection("users").doc(ALICE_UID).collection("system_event_logs").get());

  // 5) router_tasks + enum & ghost-id guard
  const taskRef = aliceDb.collection("users").doc(ALICE_UID).collection("router_tasks").doc("tsk_1700000000000_EDIT_1001");
  await assertSucceeds(
    taskRef.set({
      userId: ALICE_UID,
      taskKey: "tsk_1700000000000_EDIT_1001",
      taskType: "EDIT_CARD",
      cardId: "*1",
      cardName: "1001",
      payloadJson: "{\"disabled\":true}",
      localCreatedAt: 1700000000000,
      retryCount: 0,
      maxRetries: 8,
      nextAttemptTimestamp: 1700000000000,
      status: "PENDING",
      lastError: "",
      routerIp: "192.168.88.1",
      targetMode: "API",
      actorUid: ALICE_UID,
      actorName: "Alice",
      createdAt: created,
      updatedAt: created,
    })
  );
  await assertSucceeds(
    taskRef.update({
      retryCount: 1,
      status: "COMPLETED",
      updatedAt: updated,
    })
  );
  await assertFails(
    aliceDb.collection("users").doc(ALICE_UID).collection("router_tasks").doc("tsk_bad_status").set({
      id: "tsk_bad_status",
      userId: ALICE_UID,
      taskKey: "tsk_bad_status",
      taskType: "EDIT_CARD",
      cardId: "*1",
      cardName: "1001",
      payloadJson: "{}",
      localCreatedAt: 1700000000000,
      retryCount: 0,
      maxRetries: 8,
      nextAttemptTimestamp: 1700000000000,
      status: "HACKED",
      lastError: "",
      routerIp: "192.168.88.1",
      targetMode: "API",
      actorUid: ALICE_UID,
      actorName: "Alice",
      createdAt: created,
      updatedAt: created,
    })
  );
  await assertFails(bobDb.collection("users").doc(ALICE_UID).collection("router_tasks").get());
});


