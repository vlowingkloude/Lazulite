import {
  AfterViewInit,
  Component,
  ElementRef,
  Input,
  OnChanges,
  OnDestroy,
  SimpleChanges,
  ViewChild
} from '@angular/core';
import * as d3 from 'd3';
import { ArchitectureSnapshot, CollectionNode, RelationshipEdge, StoreNode } from '../../models/architecture.model';

interface GraphNode extends d3.SimulationNodeDatum {
  id: string;
  label: string;
  shortLabel: string;
  kind: 'store' | 'collection';
  storeType?: string;
  collectionKind?: string;
  currentTs?: number;
  width: number;
  height: number;
  radius: number;
  collideRadius: number;
}

interface GraphLink extends d3.SimulationLinkDatum<GraphNode> {
  id: string;
  type: string;
  curve: number;
  labelT: number;
  labelOffset: number;
}

/**
 * Minimal node-link visualization of the architecture, similar to the graph
 * view of a Cypher result in Neo4j Browser or Polypheny.
 *
 * <p>Stores are rounded rectangles, collections are circles, and every
 * relationship is a labeled arrow. The drawing is a one-shot force layout,
 * nodes can be dragged, and the canvas can be zoomed and panned.</p>
 */
@Component({
  selector: 'app-architecture-graph',
  standalone: true,
  template: `<div class="architecture-chart" #chart></div>`,
  styles: [`
    :host {
      display: block;
    }

    .architecture-chart {
      width: 100%;
      height: 520px;
      background: #f8fafc;
      border: 1px solid #d8dbe0;
      border-radius: 0.375rem;
      overflow: hidden;
      user-select: none;
    }
  `]
})
export class ArchitectureGraphComponent implements AfterViewInit, OnChanges, OnDestroy {
  @ViewChild('chart', { static: true }) private chart!: ElementRef<HTMLDivElement>;

  @Input() snapshot!: ArchitectureSnapshot;
  /** Shows each collection's current sync timestamp instead of its kind. */
  @Input() showFreshness = false;
  /** Renders only collection nodes, hiding stores and relationships. */
  @Input() collectionsOnly = false;

  private width = 0;
  private height = 0;
  private svgElement?: SVGSVGElement;
  private rootElement?: SVGGElement;
  private zoomBehavior?: d3.ZoomBehavior<SVGSVGElement, unknown>;
  private links: GraphLink[] = [];

  private nodeSelection?: d3.Selection<SVGGElement, GraphNode, SVGGElement, unknown>;
  private linkSelection?: d3.Selection<SVGPathElement, GraphLink, SVGGElement, unknown>;
  private linkLabelSelection?: d3.Selection<SVGTextElement, GraphLink, SVGGElement, unknown>;

  /** Positions changed by dragging; they are kept across re-renders. */
  private readonly manualPositions = new Map<string, { x: number; y: number }>();

  private resizeObserver?: ResizeObserver;
  private resizeHandle?: number;
  private dragging = false;

  ngAfterViewInit(): void {
    this.render();

    this.resizeObserver = new ResizeObserver(() => {
      if (this.resizeHandle != null) {
        cancelAnimationFrame(this.resizeHandle);
      }
      this.resizeHandle = requestAnimationFrame(() => {
        const host = this.chart.nativeElement;
        if (host.clientWidth === 0 || host.clientHeight === 0) {
          return;
        }
        if (host.clientWidth === this.width && host.clientHeight === this.height) {
          return;
        }
        this.render();
      });
    });
    this.resizeObserver.observe(this.chart.nativeElement);
  }

  ngOnChanges(changes: SimpleChanges): void {
    if ((changes['snapshot'] || changes['showFreshness'] || changes['collectionsOnly']) && this.chart) {
      this.render();
    }
  }

  ngOnDestroy(): void {
    this.resizeObserver?.disconnect();
    if (this.resizeHandle != null) {
      cancelAnimationFrame(this.resizeHandle);
    }
  }

  private render(): void {
    if (!this.snapshot || !this.chart) {
      return;
    }

    const host = this.chart.nativeElement;
    const width = Math.max(320, host.clientWidth || 900);
    const height = Math.max(320, host.clientHeight || 520);

    d3.select(host).selectAll('*').remove();

    this.width = width;
    this.height = height;

    const graph = this.buildGraph();
    this.links = graph.links;

    const svg = d3.select(host)
      .append('svg')
      .attr('width', width)
      .attr('height', height)
      .attr('viewBox', `0 0 ${width} ${height}`)
      .style('display', 'block')
      .style('touch-action', 'none');

    if (graph.nodes.length === 0) {
      svg.append('text')
        .attr('x', width / 2)
        .attr('y', height / 2)
        .attr('text-anchor', 'middle')
        .attr('font-size', 13)
        .attr('font-family', 'sans-serif')
        .attr('fill', '#adb5bd')
        .text('No stores or collections declared yet.');
      this.svgElement = undefined;
      this.rootElement = undefined;
      return;
    }

    this.layout(graph.nodes, graph.links);
    this.placeLabels(graph.links, graph.nodes);

    this.svgElement = svg.node() ?? undefined;

    const root = svg.append('g');
    this.rootElement = root.node() ?? undefined;

    svg.append('defs')
      .append('marker')
      .attr('id', 'architecture-arrow')
      .attr('viewBox', '0 -5 10 10')
      .attr('refX', 8)
      .attr('refY', 0)
      .attr('markerWidth', 6)
      .attr('markerHeight', 6)
      .attr('orient', 'auto')
      .attr('markerUnits', 'userSpaceOnUse')
      .append('path')
      .attr('d', 'M0,-5L10,0L0,5')
      .attr('fill', '#868e96');

    const link = root.append('g')
      .selectAll<SVGPathElement, GraphLink>('path')
      .data(graph.links, d => d.id)
      .join('path')
      .attr('fill', 'none')
      .attr('stroke', '#868e96')
      .attr('stroke-width', 1.4)
      .attr('marker-end', 'url(#architecture-arrow)');

    const linkLabel = root.append('g')
      .selectAll<SVGTextElement, GraphLink>('text')
      .data(graph.links, d => d.id)
      .join('text')
      .attr('text-anchor', 'middle')
      .attr('dy', -4)
      .attr('font-size', 10)
      .attr('font-family', 'sans-serif')
      .attr('fill', '#495057')
      .attr('paint-order', 'stroke')
      .attr('stroke', '#f8fafc')
      .attr('stroke-width', 4)
      .attr('stroke-linejoin', 'round')
      .text(d => d.type);

    const node = root.append('g')
      .selectAll<SVGGElement, GraphNode>('g.node')
      .data(graph.nodes, d => d.id)
      .join('g')
      .style('cursor', 'grab')
      .on('pointerenter', (_event: PointerEvent, d: GraphNode) => {
        if (!this.dragging) {
          this.highlight(d);
        }
      })
      .on('pointerleave', () => {
        if (!this.dragging) {
          this.clearHighlight();
        }
      })
      .call(this.dragBehavior());

    this.appendStoreShapes(node);
    this.appendCollectionShapes(node);
    node.append('title').text(d => {
      if (d.kind === 'collection' && this.showFreshness) {
        return `${d.label} (${(d.collectionKind ?? 'TABLE').toLowerCase()}, currentTs ${d.currentTs ?? 0})`;
      }
      return d.label;
    });

    this.nodeSelection = node;
    this.linkSelection = link;
    this.linkLabelSelection = linkLabel;

    const zoom = d3.zoom<SVGSVGElement, unknown>()
      .scaleExtent([0.15, 3])
      .filter(event => !event.button)
      .on('zoom', (event: d3.D3ZoomEvent<SVGSVGElement, unknown>) => {
        root.attr('transform', event.transform.toString());
      });
    svg.call(zoom);
    this.zoomBehavior = zoom;

    // Double click fits the drawing back into view instead of zooming in.
    svg.on('dblclick.zoom', null);
    svg.on('dblclick', () => this.fitToContent(300));

    this.updateGeometry();
    requestAnimationFrame(() => this.fitToContent(0));
  }

  private buildGraph(): { nodes: GraphNode[]; links: GraphLink[] } {
    const snapshot = this.snapshot;
    const collections = snapshot.collections.map(collection => this.toCollectionNode(collection));
    const nodes: GraphNode[] = this.collectionsOnly
      ? collections
      : [...snapshot.stores.map(store => this.toStoreNode(store)), ...collections];

    const collectionNames = new Set(snapshot.collections.map(collection => collection.name.toLowerCase()));
    const storeNames = new Set(snapshot.stores.map(store => store.name.toLowerCase()));
    const resolve = (name: string): string | null => {
      const key = name.toLowerCase();
      if (collectionNames.has(key)) {
        return `collection:${name}`;
      }
      if (!this.collectionsOnly && storeNames.has(key)) {
        return `store:${name}`;
      }
      return null;
    };

    const links: GraphLink[] = [];
    snapshot.relationships.forEach((edge: RelationshipEdge, index: number) => {
      const source = resolve(edge.source);
      const target = resolve(edge.target);
      if (!source || !target) {
        return;
      }
      links.push({
        id: `link:${index}:${edge.type}:${source}:${target}`,
        source,
        target,
        type: edge.type,
        curve: 0,
        labelT: 0.5,
        labelOffset: 0
      });
    });

    this.assignCurvature(links);
    return { nodes, links };
  }

  private toStoreNode(store: StoreNode): GraphNode {
    const label = store.name;
    const width = Math.max(126, Math.min(232, label.length * 8 + 40));
    return {
      id: `store:${store.name}`,
      label,
      shortLabel: this.truncate(label, 24),
      kind: 'store',
      storeType: store.type,
      width,
      height: 46,
      radius: Math.max(width, 46) / 2,
      collideRadius: Math.max(width, 46) / 2 + 8
    };
  }

  private toCollectionNode(collection: CollectionNode): GraphNode {
    const label = collection.name;
    const lines = this.collectionLines(label);
    const longest = lines.reduce((max, line) => Math.max(max, line.length), 0);
    const radius = Math.min(46, Math.max(30, 15 + longest * 2.4));
    return {
      id: `collection:${collection.name}`,
      label,
      shortLabel: this.truncate(label, 20),
      kind: 'collection',
      collectionKind: collection.kind,
      currentTs: collection.freshnessState?.currentTs,
      width: radius * 2,
      height: radius * 2,
      radius,
      collideRadius: radius + 18
    };
  }

  /** Splits a collection name into at most two lines, preferably at '_'. */
  private collectionLines(label: string): string[] {
    if (label.length <= 9) {
      return [label];
    }
    const parts = label.split('_').filter(part => part.length > 0);
    if (parts.length >= 2) {
      let best = 1;
      let bestDiff = Number.POSITIVE_INFINITY;
      for (let i = 1; i < parts.length; i++) {
        const left = parts.slice(0, i).join('_').length;
        const right = parts.slice(i).join('_').length;
        const diff = Math.abs(left - right);
        if (diff < bestDiff) {
          bestDiff = diff;
          best = i;
        }
      }
      return [
        this.truncate(parts.slice(0, best).join('_'), 12),
        this.truncate(parts.slice(best).join('_'), 12)
      ];
    }
    return [this.truncate(label, 13)];
  }

  /**
   * One-shot force layout. Running the simulation to completion up front keeps
   * the result stable (no jitter on every render) while still producing the
   * organic node placement of a Cypher result graph.
   */
  private layout(nodes: GraphNode[], links: GraphLink[]): void {
    nodes.forEach((node, index) => {
      const angle = -Math.PI / 2 + (2 * Math.PI * index) / nodes.length;
      const radius = Math.min(this.width, this.height) * 0.3 * (0.85 + 0.15 * ((index * 37) % 10) / 10);
      node.x = this.width / 2 + Math.cos(angle) * radius;
      node.y = this.height / 2 + Math.sin(angle) * radius;
    });

    const simulation = d3.forceSimulation<GraphNode>(nodes)
      .force('link', d3.forceLink<GraphNode, GraphLink>(links)
        .id(d => d.id)
        .distance(d => d.type === 'StoresOn' ? 170 : 280)
        .strength(d => d.type === 'StoresOn' ? 0.85 : 0.35))
      .force('charge', d3.forceManyBody<GraphNode>().strength(-900).distanceMax(800))
      .force('collide', d3.forceCollide<GraphNode>().radius(d => d.collideRadius).strength(1).iterations(2))
      .force('x', d3.forceX<GraphNode>(this.width / 2).strength(0.03))
      .force('y', d3.forceY<GraphNode>(this.height / 2).strength(0.04))
      .stop();
    for (let i = 0; i < 350; i++) {
      simulation.tick();
    }

    for (const node of nodes) {
      const position = this.manualPositions.get(node.id);
      if (position) {
        node.x = position.x;
        node.y = position.y;
      }
    }
  }

  /** Spreads multiple relationships between the same node pair. */
  private assignCurvature(links: GraphLink[]): void {
    const groups = new Map<string, GraphLink[]>();
    for (const link of links) {
      const key = [String(link.source), String(link.target)].sort().join('|');
      const group = groups.get(key) ?? [];
      group.push(link);
      groups.set(key, group);
    }
    for (const group of groups.values()) {
      if (group.length < 2) {
        continue;
      }
      const middle = (group.length - 1) / 2;
      group.forEach((link, index) => {
        link.curve = (index - middle) * 20;
      });
    }
  }

  /**
   * Moves relationship labels along the edge (and slightly to the side) so
   * that they do not sit on top of unrelated nodes.
   */
  private placeLabels(links: GraphLink[], nodes: GraphNode[]): void {
    const candidates: Array<{ t: number; offset: number }> = [];
    for (const t of [0.5, 0.42, 0.58, 0.34, 0.66, 0.26, 0.74]) {
      for (const offset of [0, 10, -10, 20, -20]) {
        candidates.push({ t, offset });
      }
    }

    for (const link of links) {
      const halfWidth = link.type.length * 3 + 2;
      const halfHeight = 6;
      let chosen = { t: 0.5, offset: 0 };
      for (const candidate of candidates) {
        const point = this.pointOnLink(link, candidate.t, candidate.offset);
        if (point && this.labelFits(point.x, point.y, halfWidth, halfHeight, nodes)) {
          chosen = candidate;
          break;
        }
      }
      link.labelT = chosen.t;
      link.labelOffset = chosen.offset;
    }
  }

  private pointOnLink(link: GraphLink, t: number, offset: number): { x: number; y: number } | null {
    const geometry = this.linkCurve(link, link.curve);
    if (!geometry) {
      return null;
    }
    const { source, target, controlX, controlY } = geometry;
    if (source === target) {
      return { x: source.x ?? 0, y: (source.y ?? 0) - source.radius * 2.1 };
    }
    const x = (1 - t) * (1 - t) * (source.x ?? 0) + 2 * (1 - t) * t * controlX + t * t * (target.x ?? 0);
    const y = (1 - t) * (1 - t) * (source.y ?? 0) + 2 * (1 - t) * t * controlY + t * t * (target.y ?? 0);
    if (offset === 0) {
      return { x, y };
    }
    const dx = (target.x ?? 0) - (source.x ?? 0);
    const dy = (target.y ?? 0) - (source.y ?? 0);
    const distance = Math.max(1, Math.hypot(dx, dy));
    return { x: x + (-dy / distance) * offset, y: y + (dx / distance) * offset };
  }

  private labelFits(x: number, y: number, halfWidth: number, halfHeight: number, nodes: GraphNode[]): boolean {
    for (const node of nodes) {
      const nodeX = node.x ?? 0;
      const nodeY = node.y ?? 0;
      if (node.kind === 'store') {
        if (Math.abs(x - nodeX) < node.width / 2 + halfWidth
          && Math.abs(y - nodeY) < node.height / 2 + halfHeight) {
          return false;
        }
      } else {
        const dx = Math.max(Math.abs(x - nodeX) - node.radius, 0);
        const dy = Math.max(Math.abs(y - nodeY) - node.radius, 0);
        if (Math.hypot(dx, dy) < Math.max(halfWidth, halfHeight) + 4) {
          return false;
        }
      }
    }
    return true;
  }

  private appendStoreShapes(node: d3.Selection<SVGGElement, GraphNode, SVGGElement, unknown>): void {
    const stores = node.filter(d => d.kind === 'store');

    stores.append('rect')
      .attr('x', d => -d.width / 2)
      .attr('y', d => -d.height / 2)
      .attr('width', d => d.width)
      .attr('height', d => d.height)
      .attr('rx', 9)
      .attr('ry', 9)
      .attr('fill', '#e7f0fa')
      .attr('stroke', '#1a6bb5')
      .attr('stroke-width', 1.5);

    stores.append('text')
      .attr('text-anchor', 'middle')
      .attr('y', -2)
      .attr('font-size', 12)
      .attr('font-weight', 600)
      .attr('font-family', 'sans-serif')
      .attr('fill', '#212529')
      .text(d => d.shortLabel);

    stores.append('text')
      .attr('text-anchor', 'middle')
      .attr('y', 13)
      .attr('font-size', 9)
      .attr('letter-spacing', '0.04em')
      .attr('font-family', 'sans-serif')
      .attr('fill', '#6c757d')
      .text(d => (d.storeType ?? 'store').toUpperCase());
  }

  private appendCollectionShapes(node: d3.Selection<SVGGElement, GraphNode, SVGGElement, unknown>): void {
    const collections = node.filter(d => d.kind === 'collection');

    collections.append('circle')
      .attr('r', d => d.radius)
      .attr('fill', '#ffffff')
      .attr('stroke', '#495057')
      .attr('stroke-width', 1.5);

    const component = this;
    collections.append('text')
      .attr('text-anchor', 'middle')
      .attr('font-size', 10)
      .attr('font-weight', 600)
      .attr('font-family', 'sans-serif')
      .attr('fill', '#212529')
      .each(function (d: GraphNode) {
        const lines = component.collectionLines(d.label);
        const lineHeight = 12;
        const firstDy = -((lines.length - 1) * lineHeight) / 2 + 3.5;
        const text = d3.select(this as SVGTextElement);
        lines.forEach((line, index) => {
          text.append('tspan')
            .attr('x', 0)
            .attr('dy', index === 0 ? firstDy : lineHeight)
            .text(line);
        });
      });

    collections.append('text')
      .attr('text-anchor', 'middle')
      .attr('y', d => d.radius + 14)
      .attr('font-size', 9)
      .attr('font-weight', 600)
      .attr('letter-spacing', '0.04em')
      .attr('font-family', 'sans-serif')
      .attr('fill', d => this.showFreshness ? '#1a6bb5' : '#868e96')
      .text(d => this.showFreshness
        ? `ts ${d.currentTs ?? 0}`
        : (d.collectionKind ?? 'TABLE').toUpperCase());
  }

  private dragBehavior(): d3.DragBehavior<SVGGElement, GraphNode, GraphNode | d3.SubjectPosition> {
    return d3.drag<SVGGElement, GraphNode>()
      .on('start', (event: d3.D3DragEvent<SVGGElement, GraphNode, GraphNode>, d: GraphNode) => {
        this.dragging = true;
        this.clearHighlight();
        d3.select(event.sourceEvent?.target as Element | null).style('cursor', 'grabbing');
      })
      .on('drag', (event: d3.D3DragEvent<SVGGElement, GraphNode, GraphNode>, d: GraphNode) => {
        d.x = event.x;
        d.y = event.y;
        this.updateGeometry();
      })
      .on('end', (event: d3.D3DragEvent<SVGGElement, GraphNode, GraphNode>, d: GraphNode) => {
        this.dragging = false;
        d.x = event.x;
        d.y = event.y;
        this.manualPositions.set(d.id, { x: event.x, y: event.y });
        this.updateGeometry();
        d3.select(event.sourceEvent?.target as Element | null).style('cursor', 'grab');
      });
  }

  private updateGeometry(): void {
    this.linkSelection?.attr('d', d => this.linkPath(d));
    this.linkLabelSelection
      ?.attr('x', d => this.linkLabelPoint(d).x)
      .attr('y', d => this.linkLabelPoint(d).y);
    this.nodeSelection?.attr('transform', d => `translate(${d.x ?? 0},${d.y ?? 0})`);
  }

  private linkNode(link: GraphLink, end: 'source' | 'target'): GraphNode | null {
    const value = end === 'source' ? link.source : link.target;
    return typeof value === 'object' ? value : null;
  }

  private linkCurve(link: GraphLink, curve: number): {
    source: GraphNode;
    target: GraphNode;
    controlX: number;
    controlY: number;
  } | null {
    const source = this.linkNode(link, 'source');
    const target = this.linkNode(link, 'target');
    if (!source || !target) {
      return null;
    }
    const sx = source.x ?? 0;
    const sy = source.y ?? 0;
    const tx = target.x ?? 0;
    const ty = target.y ?? 0;
    const dx = tx - sx;
    const dy = ty - sy;
    const distance = Math.max(1, Math.hypot(dx, dy));
    return {
      source,
      target,
      controlX: (sx + tx) / 2 + (-dy / distance) * curve * 2,
      controlY: (sy + ty) / 2 + (dx / distance) * curve * 2
    };
  }

  private linkPath(link: GraphLink): string {
    const geometry = this.linkCurve(link, link.curve);
    if (!geometry) {
      return '';
    }
    const { source, target, controlX, controlY } = geometry;
    const sx = source.x ?? 0;
    const sy = source.y ?? 0;
    const tx = target.x ?? 0;
    const ty = target.y ?? 0;

    if (source === target) {
      const radius = source.radius + 10;
      return `M${sx - radius * 0.7},${sy - radius * 0.4}`
        + ` C${sx - radius * 1.9},${sy - radius * 2.2}`
        + ` ${sx + radius * 1.9},${sy - radius * 2.2}`
        + ` ${sx + radius * 0.7},${sy - radius * 0.4}`;
    }

    const start = this.boundaryPoint(source, controlX, controlY);
    const end = this.boundaryPoint(target, controlX, controlY);
    return `M${start.x},${start.y} Q${controlX},${controlY} ${end.x},${end.y}`;
  }

  private linkLabelPoint(link: GraphLink): { x: number; y: number } {
    return this.pointOnLink(link, link.labelT, link.labelOffset) ?? { x: 0, y: 0 };
  }

  /** Intersects the ray from a node center with its circle or rounded rect. */
  private boundaryPoint(node: GraphNode, towardX: number, towardY: number): { x: number; y: number } {
    const centerX = node.x ?? 0;
    const centerY = node.y ?? 0;
    let dx = towardX - centerX;
    let dy = towardY - centerY;
    if (dx === 0 && dy === 0) {
      dx = 0;
      dy = -1;
    }
    if (node.kind === 'store') {
      const halfWidth = node.width / 2 + 2;
      const halfHeight = node.height / 2 + 2;
      const scaleX = dx === 0 ? Number.POSITIVE_INFINITY : halfWidth / Math.abs(dx);
      const scaleY = dy === 0 ? Number.POSITIVE_INFINITY : halfHeight / Math.abs(dy);
      const scale = Math.min(scaleX, scaleY);
      return { x: centerX + dx * scale, y: centerY + dy * scale };
    }
    const distance = Math.max(1, Math.hypot(dx, dy));
    return {
      x: centerX + (dx / distance) * (node.radius + 2),
      y: centerY + (dy / distance) * (node.radius + 2)
    };
  }

  private highlight(focus: GraphNode): void {
    const neighbours = new Set<string>([focus.id]);
    for (const link of this.links) {
      const source = this.linkNode(link, 'source');
      const target = this.linkNode(link, 'target');
      if (!source || !target) {
        continue;
      }
      if (source.id === focus.id) {
        neighbours.add(target.id);
      }
      if (target.id === focus.id) {
        neighbours.add(source.id);
      }
    }

    this.nodeSelection?.attr('opacity', node => neighbours.has(node.id) ? 1 : 0.2);
    this.linkSelection?.attr('opacity', link => {
      const source = this.linkNode(link, 'source');
      const target = this.linkNode(link, 'target');
      return source && target && (source.id === focus.id || target.id === focus.id) ? 1 : 0.06;
    });
    this.linkLabelSelection?.attr('opacity', link => {
      const source = this.linkNode(link, 'source');
      const target = this.linkNode(link, 'target');
      return source && target && (source.id === focus.id || target.id === focus.id) ? 1 : 0.06;
    });
  }

  private clearHighlight(): void {
    this.nodeSelection?.attr('opacity', 1);
    this.linkSelection?.attr('opacity', 1);
    this.linkLabelSelection?.attr('opacity', 1);
  }

  private fitToContent(duration: number): void {
    if (!this.svgElement || !this.rootElement || !this.zoomBehavior) {
      return;
    }
    const box = this.rootElement.getBBox();
    if (box.width <= 0 || box.height <= 0) {
      return;
    }
    const padding = 44;
    const scale = Math.min(
      (this.width - padding * 2) / box.width,
      (this.height - padding * 2) / box.height,
      1.35
    );
    const k = Math.max(0.15, Math.min(3, scale));
    const transform = d3.zoomIdentity
      .translate(
        this.width / 2 - k * (box.x + box.width / 2),
        this.height / 2 - k * (box.y + box.height / 2)
      )
      .scale(k);

    d3.select(this.svgElement)
      .transition()
      .duration(duration)
      .call(this.zoomBehavior.transform, transform);
  }

  private truncate(value: string, max: number): string {
    return value.length <= max ? value : `${value.slice(0, max - 1)}…`;
  }
}
