export type Role = 'PRIMARY' | 'SECONDARY' | 'PROMOTABLE_SECONDARY' | 'NONE';

export interface StoreNode {
  name: string;
  type: string;
  properties: Record<string, unknown>;
}

export interface CollectionNode {
  name: string;
  kind: 'TABLE' | 'NODE' | 'EDGE';
  labels: string[];
  properties: Record<string, unknown>;
  storeName: string | null;
  role: Role;
  freshnessState?: {
    currentTs: number;
  };
}

export interface RelationshipEdge {
  type: string;
  source: string;
  target: string;
  properties: Record<string, unknown>;
}

export interface ArchitectureSnapshot {
  version: number;
  stores: StoreNode[];
  collections: CollectionNode[];
  relationships: RelationshipEdge[];
}

export interface ApplyReport {
  version: number;
  createdTables: number;
  clearedGraphCollections: number;
  statements: string[];
  errors: string[];
}

export interface ArchitectureSubmitResponse {
  architecture: ArchitectureSnapshot;
  lastApplyReport: ApplyReport | null;
}

export type QueryPath = 'DIRECT' | 'QUERY_INTERFACE';

export interface QueryRequest {
  query: string;
  acceptableFreshness: number | null;
}

export interface IngestReport {
  datasetPath: string;
  collections: CollectionIngestResult[];
  errors: string[];
  durationMs: number;
}

export interface CollectionIngestResult {
  collection: string;
  kind: string;
  store: string;
  rows: number;
  durationMs: number;
  error: string | null;
}

export interface QueryResponse {
  query: string;
  path: QueryPath;
  executed: boolean;
  status: 'OK' | 'ERROR' | 'NOT_IMPLEMENTED';
  engine: string | null;
  collection: string | null;
  acceptableFreshness: number | null;
  columns: string[];
  rows: Record<string, unknown>[];
  updateCount: number;
  replicationSeq: number | null;
  replicationTargets: string[];
  latencyMs: number | null;
  error: string | null;
}
