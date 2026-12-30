import { Component, OnInit } from '@angular/core';
import { DatePipe, NgClass, NgForOf, NgIf } from '@angular/common';
import { ArchitectureService } from '../../services/architecture.service';
import { ArchitectureGraphComponent } from '../../components/architecture-graph/architecture-graph.component';
import { ArchitectureSnapshot, CollectionNode } from '../../models/architecture.model';

@Component({
  selector: 'app-status',
  standalone: true,
  imports: [
    DatePipe,
    NgClass,
    NgForOf,
    NgIf,
    ArchitectureGraphComponent
  ],
  templateUrl: './status.component.html',
  styleUrl: './status.component.scss'
})
export class StatusComponent implements OnInit {
  snapshot: ArchitectureSnapshot | null = null;
  busy = false;
  error = '';
  lastLoaded: Date | null = null;

  constructor(private readonly architectureService: ArchitectureService) {}

  ngOnInit(): void {
    this.load();
  }

  load(): void {
    this.busy = true;
    this.error = '';
    this.architectureService.getArchitecture().subscribe({
      next: snapshot => {
        this.snapshot = snapshot;
        this.lastLoaded = new Date();
        this.busy = false;
      },
      error: err => {
        this.error = this.message(err);
        this.busy = false;
      }
    });
  }

  currentTs(collection: CollectionNode): number {
    return collection.freshnessState?.currentTs ?? 0;
  }

  roleBadgeClass(role: string): string {
    switch (role) {
      case 'PRIMARY':
        return 'text-bg-success';
      case 'SECONDARY':
        return 'text-bg-primary';
      case 'PROMOTABLE_SECONDARY':
        return 'text-bg-warning';
      default:
        return 'text-bg-light';
    }
  }

  private message(err: any): string {
    return err?.error?.error || err?.error?.message || err?.message || JSON.stringify(err);
  }
}
