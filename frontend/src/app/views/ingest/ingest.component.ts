import { Component } from '@angular/core';
import { FormsModule } from '@angular/forms';
import { NgForOf, NgIf } from '@angular/common';
import { ArchitectureService } from '../../services/architecture.service';
import { IngestReport } from '../../models/architecture.model';

@Component({
  selector: 'app-ingest',
  standalone: true,
  imports: [
    FormsModule,
    NgForOf,
    NgIf
  ],
  templateUrl: './ingest.component.html',
  styleUrl: './ingest.component.scss'
})
export class IngestComponent {
  path = '';
  busy = false;
  error = '';
  report: IngestReport | null = null;

  constructor(private readonly architectureService: ArchitectureService) {}

  ingest(): void {
    if (!this.path.trim()) {
      return;
    }
    this.busy = true;
    this.error = '';
    this.architectureService.ingest(this.path.trim()).subscribe({
      next: report => {
        this.report = report;
        this.busy = false;
      },
      error: err => {
        this.error = this.message(err);
        this.busy = false;
      }
    });
  }

  get totalRows(): number {
    return this.report?.collections.reduce((sum, item) => sum + item.rows, 0) ?? 0;
  }

  get succeededCount(): number {
    return this.report?.collections.filter(item => !item.error).length ?? 0;
  }

  private message(err: any): string {
    return err?.error?.error || err?.error?.message || err?.message || JSON.stringify(err);
  }
}
