import { Component, OnInit } from '@angular/core';
import { FormsModule } from '@angular/forms';
import { NgClass, NgForOf, NgIf } from '@angular/common';
import { Observable, switchMap } from 'rxjs';
import { ArchitectureService } from '../../services/architecture.service';
import { ArchitectureGraphComponent } from '../../components/architecture-graph/architecture-graph.component';
import { ApplyReport, ArchitectureSnapshot } from '../../models/architecture.model';

@Component({
  selector: 'app-architecture',
  standalone: true,
  imports: [
    FormsModule,
    NgClass,
    NgForOf,
    NgIf,
    ArchitectureGraphComponent
  ],
  templateUrl: './architecture.component.html',
  styleUrl: './architecture.component.scss'
})
export class ArchitectureComponent implements OnInit {
  cypher = '';
  replaceExisting = true;
  busy = false;
  error = '';
  snapshot: ArchitectureSnapshot | null = null;
  applyReport: ApplyReport | null = null;
  knowsEdgeDisabled = false;

  constructor(private readonly architectureService: ArchitectureService) {}

  ngOnInit(): void {
    this.load();
  }

  load(): void {
    this.architectureService.getArchitecture().subscribe({
      next: snapshot => {
        this.snapshot = snapshot;
        this.applyReport = null;
      },
      error: err => this.error = this.message(err)
    });
  }

  submitAndApply(): void {
    this.run(
      () => this.architectureService.submitCypher(this.cypher, this.replaceExisting).pipe(
        switchMap(response => {
          this.snapshot = response.architecture;
          this.applyReport = response.lastApplyReport;
          return this.architectureService.applyArchitecture();
        })
      ),
      report => {
        this.applyReport = report;
        this.error = report.errors.length > 0 ? report.errors.join('\n') : '';
      }
    );
  }

  get hasKnowsEdge(): boolean {
    return this.snapshot?.collections.some(collection => collection.name === 'knows_edge') ?? false;
  }

  disableKnowsEdge(): void {
    this.run(
      () => this.architectureService.disableCollection('knows_edge'),
      () => {
        this.knowsEdgeDisabled = true;
      }
    );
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

  private run<T>(action: () => Observable<T>, next: (result: T) => void): void {
    this.busy = true;
    this.error = '';
    action().subscribe({
      next: result => {
        next(result);
        this.busy = false;
      },
      error: err => {
        this.error = this.message(err);
        this.busy = false;
      }
    });
  }

  private message(err: any): string {
    return err?.error?.error || err?.error?.message || err?.message || JSON.stringify(err);
  }
}
