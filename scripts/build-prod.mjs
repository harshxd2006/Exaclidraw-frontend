import fs from "node:fs";
import path from "node:path";
import { fileURLToPath } from "node:url";

const __filename = fileURLToPath(import.meta.url);
const __dirname = path.dirname(__filename);
const projectRoot = path.resolve(__dirname, "..");

const RUNTIME_FILES = ["index.html"];
const RUNTIME_DIRS = ["components", "css", "js"];
const FORBIDDEN_PROD_PATHS = [
    "dev",
    "dev/websocket-test.html",
    "dev/websocket-test.js",
    "websocket-test.html",
    "websocket-test.js",
    "tests",
    "exacollab-backend"
];

export function buildProductionBundle(outputDir = path.join(projectRoot, "dist")) {
    fs.rmSync(outputDir, { recursive: true, force: true });
    fs.mkdirSync(outputDir, { recursive: true });

    for (const file of RUNTIME_FILES) {
        const src = path.join(projectRoot, file);
        const dest = path.join(outputDir, file);
        fs.copyFileSync(src, dest);
    }

    for (const dir of RUNTIME_DIRS) {
        const srcDir = path.join(projectRoot, dir);
        const destDir = path.join(outputDir, dir);
        fs.cpSync(srcDir, destDir, { recursive: true });
    }

    for (const forbidden of FORBIDDEN_PROD_PATHS) {
        const checkPath = path.join(outputDir, forbidden);
        if (fs.existsSync(checkPath)) {
            throw new Error(`Forbidden development artifact found in production output: ${forbidden}`);
        }
    }

    return outputDir;
}

if (process.argv[1] && path.resolve(process.argv[1]) === __filename) {
    const outArg = process.argv[2];
    const targetDir = outArg ? path.resolve(outArg) : path.join(projectRoot, "dist");
    const builtDir = buildProductionBundle(targetDir);
    console.log(`Built production frontend bundle cleanly at ${builtDir}`);
}

