import { describe, expect, it } from "vitest";
import SwaggerParser from "@apidevtools/swagger-parser";
import { readdirSync, readFileSync } from "node:fs";
import { join } from "node:path";
import { schemas, type SchemaName } from "../src/wire";

const dir = join(__dirname, "..", "..", "test-fixtures", "wire");

interface Case {
  name: string;
  value: unknown;
}
interface FixtureFile {
  schema: SchemaName;
  valid: Case[];
  invalid: Case[];
}

const files = readdirSync(dir).filter((f) => f.endsWith(".json"));

it("publishes an OpenAPI 3.1 document covering every shared schema", async () => {
  const api = await SwaggerParser.validate(join(__dirname, "..", "openapi.yaml"), {
    resolve: { external: false },
  });
  if (!("openapi" in api)) throw new Error("Expected an OpenAPI document");
  expect(api.openapi).toMatch(/^3\.1\./);
  for (const key of Object.keys(schemas)) {
    const name = key[0].toUpperCase() + key.slice(1);
    expect(api.components?.schemas).toHaveProperty(name);
  }
});

describe("shared wire fixtures", () => {
  it("has fixtures for every schema", () => {
    const covered = files.map((f) => (JSON.parse(readFileSync(join(dir, f), "utf8")) as FixtureFile).schema);
    expect(covered.sort()).toEqual(Object.keys(schemas).sort());
  });

  for (const f of files) {
    const fx = JSON.parse(readFileSync(join(dir, f), "utf8")) as FixtureFile;
    describe(fx.schema, () => {
      const schema = schemas[fx.schema];
      for (const c of fx.valid) it(`accepts ${c.name}`, () => expect(schema.safeParse(c.value).success).toBe(true));
      for (const c of fx.invalid) it(`rejects ${c.name}`, () => expect(schema.safeParse(c.value).success).toBe(false));
    });
  }
});
