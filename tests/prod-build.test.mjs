import assert from "node:assert/strict";
import fs from "node:fs";
import os from "node:os";
import path from "node:path";
import test from "node:test";
import { buildProductionBundle } from "../scripts/build-prod.mjs";

test("production build includes runtime assets and excludes dev WebSocket test pages", () => {
    const tempDist = fs.mkdtempSync(path.join(os.tmpdir(), "exacollab-prod-dist-"));
    try {
        buildProductionBundle(tempDist);

        assert.equal(fs.existsSync(path.join(tempDist, "index.html")), true);
        assert.equal(fs.existsSync(path.join(tempDist, "js", "main.js")), true);
        assert.equal(fs.existsSync(path.join(tempDist, "css", "base.css")), true);
        assert.equal(fs.existsSync(path.join(tempDist, "components", "topbar.html")), true);

        assert.equal(fs.existsSync(path.join(tempDist, "dev")), false);
        assert.equal(fs.existsSync(path.join(tempDist, "dev", "websocket-test.html")), false);
        assert.equal(fs.existsSync(path.join(tempDist, "dev", "websocket-test.js")), false);
        assert.equal(fs.existsSync(path.join(tempDist, "websocket-test.html")), false);
        assert.equal(fs.existsSync(path.join(tempDist, "tests")), false);
        assert.equal(fs.existsSync(path.join(tempDist, "exacollab-backend")), false);
    } finally {
        fs.rmSync(tempDist, { recursive: true, force: true });
    }
});

