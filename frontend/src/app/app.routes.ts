import { Routes } from '@angular/router';
import { ArchitectureComponent } from './views/architecture/architecture.component';
import { QueryComponent } from './views/query/query.component';
import { StatusComponent } from './views/status/status.component';
import { IngestComponent } from './views/ingest/ingest.component';

export const routes: Routes = [
  { path: '', pathMatch: 'full', redirectTo: 'architecture' },
  { path: 'architecture', component: ArchitectureComponent },
  { path: 'query', component: QueryComponent },
  { path: 'status', component: StatusComponent },
  { path: 'ingest', component: IngestComponent },
  { path: '**', redirectTo: 'architecture' }
];
