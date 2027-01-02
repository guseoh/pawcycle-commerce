import assert from "node:assert/strict";
import test from "node:test";
import { createReturnDrafts } from "./return-drafts.ts";

test("coupon restoration is one-shot and requires the same member, version and available ID", () => {
  const drafts = createReturnDrafts();
  const coupon = { memberId: 1, version: 7, id: 2 };
  drafts.saveCoupon(coupon);
  drafts.visit("/addresses", 1);
  assert.equal(drafts.takeCoupon(1, 7, [2])?.id, 2);
  assert.equal(drafts.takeCoupon(1, 7, [2]), null);
  drafts.saveCoupon(coupon);
  assert.equal(drafts.takeCoupon(2, 7, [2]), null);
  drafts.saveCoupon(coupon);
  assert.match(drafts.takeCoupon(1, 8, [2])!.notice!, /장바구니/);
  drafts.saveCoupon(coupon);
  assert.match(drafts.takeCoupon(1, 7, [])!.notice!, /사용할 수 없어/);
  drafts.saveCoupon(coupon);
  drafts.visit("/addresses", null);
  assert.equal(drafts.takeCoupon(1, 7, [2]), null);
});

test("comparison restoration is scoped to the original catalog and consumed once", () => {
  const drafts = createReturnDrafts();
  const saved = { ids: [3, 2], query: "petType=CAT", names: {}, thumbnails: {}, scrollY: 410 };
  drafts.saveComparison(saved);
  drafts.visit("/compare", null);
  assert.deepEqual(drafts.takeComparison(saved.query), saved);
  assert.equal(drafts.takeComparison(saved.query), null);
  drafts.saveComparison(saved);
  assert.equal(drafts.takeComparison(""), null);
  drafts.saveComparison(saved);
  drafts.visit("/cart", 1);
  assert.equal(drafts.takeComparison(saved.query), null);
});

test("checkout restores only an unchanged delivery destination for this member and cart", async () => {
  const drafts = createReturnDrafts();
  const address = { addressId: 3, name: "회사", isDefault: false, recipientName: "테스트", recipientPhone: "000", postalCode: "00000", addressLine1: "A", addressLine2: "B" };
  const save = () => drafts.saveAddress(1, 7, address);
  save();
  drafts.visit("/addresses", 1);
  assert.equal((await drafts.takeAddress(1, 7, [{ ...address, isDefault: true }]))?.id, 3);
  assert.equal(await drafts.takeAddress(1, 7, [address]), null);
  save();
  assert.equal(await drafts.takeAddress(2, 7, [address]), null);
  save();
  assert.equal((await drafts.takeAddress(1, 8, [address]))?.id, null);
  save();
  assert.equal((await drafts.takeAddress(1, 7, [{ ...address, addressId: 4 }]))?.id, null);
  save();
  assert.match((await drafts.takeAddress(1, 7, [{ ...address, addressLine2: "C" }]))!.notice!, /다시 선택/);
  save();
  drafts.visit("/cart", 1);
  assert.equal(await drafts.takeAddress(1, 7, [address]), null);
});

test("comparison survives the opened product detail only for the same catalog visit", () => {
  const drafts = createReturnDrafts();
  const saved = { query: "petType=DOG", ids: [1, 2], names: {}, thumbnails: {}, scrollY: 180, detailId: 3 };
  drafts.saveComparison(saved);
  drafts.visit("/products/3", 1);
  drafts.visit("/products", 1);
  assert.deepEqual(drafts.takeComparison(saved.query), saved);
  assert.equal(drafts.takeComparison(saved.query), null);
  drafts.saveComparison(saved);
  drafts.visit("/products/4", 1);
  assert.equal(drafts.takeComparison(saved.query), null);
  drafts.saveComparison(saved);
  drafts.visit("/products/3", 1);
  assert.equal(drafts.takeComparison("petType=CAT"), null);
});

test("cart edits survive one detail round trip only for the same member and cart version", () => {
  const drafts = createReturnDrafts();
  const cart = { memberId: 4, version: 8, detailId: 1, quantities: { 101: "2", 102: "" } };
  drafts.saveCart(cart);
  drafts.visit("/products/1", 4);
  drafts.visit("/cart", 4);
  assert.deepEqual(drafts.takeCart(4, 8)?.quantities, cart.quantities);
  assert.equal(drafts.takeCart(4, 8), null);
  drafts.saveCart(cart);
  assert.equal(drafts.takeCart(4, 9)?.quantities, null);
  drafts.saveCart(cart);
  assert.equal(drafts.takeCart(5, 8), null);
  for (const path of ["/products/2", "/checkout", "/login"]) {
    drafts.saveCart(cart);
    drafts.visit(path, 4);
    assert.equal(drafts.takeCart(4, 8), null);
  }
});
