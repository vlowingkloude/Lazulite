import { AfterViewInit, Component, ElementRef, HostListener, ViewChild } from '@angular/core';
import { FormsModule } from '@angular/forms';
import { NgClass, NgForOf, NgIf } from '@angular/common';
import { ArchitectureService } from '../../services/architecture.service';
import { QueryResponse } from '../../models/architecture.model';

@Component({
  selector: 'app-query',
  standalone: true,
  imports: [
    FormsModule,
    NgClass,
    NgForOf,
    NgIf
  ],
  templateUrl: './query.component.html',
  styleUrl: './query.component.scss'
})
export class QueryComponent implements AfterViewInit {
  @ViewChild('queryInput') private queryInput!: ElementRef<HTMLTextAreaElement>;

  query = '';
  acceptableFreshness: number | null = null;
  busy = false;
  history: QueryResponse[] = [];

  constructor(private readonly architectureService: ArchitectureService) {}

  ngAfterViewInit(): void {
    // Wait for the router to finish rendering before taking focus.
    setTimeout(() => this.focusQueryInput(), 0);
  }

  @HostListener('window:focus')
  onWindowFocus(): void {
    this.focusQueryInput();
  }

  @HostListener('document:visibilitychange')
  onVisibilityChange(): void {
    if (document.visibilityState === 'visible') {
      this.focusQueryInput();
    }
  }

  execute(): void {
    if (!this.query.trim()) {
      return;
    }

    const query = this.query;
    const acceptableFreshness = this.acceptableFreshness;
    this.query = '';
    this.acceptableFreshness = null;
    this.focusQueryInput();
    this.busy = true;

    this.architectureService.executeQuery({ query, acceptableFreshness }).subscribe({
      next: response => {
        this.history.unshift(response);
        this.busy = false;
      },
      error: err => {
        this.history.unshift({
          query,
          path: 'DIRECT',
          executed: false,
          status: 'ERROR',
          engine: null,
          collection: null,
          acceptableFreshness,
          columns: [],
          rows: [],
          updateCount: 0,
          replicationSeq: null,
          replicationTargets: [],
          latencyMs: null,
          error: err?.error?.error || err?.message || JSON.stringify(err)
        });
        this.busy = false;
      }
    });
  }

  private focusQueryInput(): void {
    this.queryInput?.nativeElement.focus();
  }

  clearHistory(): void {
    this.history = [];
  }

  pathBadgeClass(path: string): string {
    return path === 'DIRECT' ? 'text-bg-primary' : 'text-bg-secondary';
  }

  statusTextClass(status: string): string {
    switch (status) {
      case 'OK':
        return 'text-success';
      case 'ERROR':
        return 'text-danger';
      case 'NOT_IMPLEMENTED':
        return 'text-warning';
      default:
        return 'text-muted';
    }
  }
}
