import { HttpClient } from '@angular/common/http';
import { Injectable } from '@angular/core';
import { Observable } from 'rxjs';
import { ArchitectureSnapshot, ArchitectureSubmitResponse, ApplyReport, IngestReport, QueryRequest, QueryResponse } from '../models/architecture.model';

@Injectable({
  providedIn: 'root'
})
export class ArchitectureService {
  constructor(private readonly http: HttpClient) {}

  getArchitecture(): Observable<ArchitectureSnapshot> {
    return this.http.get<ArchitectureSnapshot>('/api/architecture');
  }

  submitCypher(cypher: string, replace: boolean = true): Observable<ArchitectureSubmitResponse> {
    return this.http.post<ArchitectureSubmitResponse>('/api/architecture', { cypher, replace });
  }

  applyArchitecture(): Observable<ApplyReport> {
    return this.http.post<ApplyReport>('/api/architecture/apply', {});
  }

  executeQuery(request: QueryRequest): Observable<QueryResponse> {
    return this.http.post<QueryResponse>('/api/query', request);
  }

  ingest(path: string): Observable<IngestReport> {
    return this.http.post<IngestReport>('/api/ingest', { path });
  }

  disableCollection(collection: string): Observable<{ collection: string; disabledCollections: string[] }> {
    return this.http.post<{ collection: string; disabledCollections: string[] }>(
      `/api/sync/collections/${encodeURIComponent(collection)}/disable`, {});
  }
}
