package dev.fusetick.trace;

/**
 * Immutable physics blackbox event serialized one-per-line to JSONL.
 * Supports both single-entity (count=null/1) and clustered records (count>=2)
 * while preserving full IEEE-754 double precision.
 */
public final class TraceEvent {
	public final long seq;
	public final long tick;
	public final String type;
	public final Integer count;
	public final Integer entityId;
	public final Integer entityIdMin;
	public final Integer entityIdMax;
	public final String uuid;
	public final Integer explosionId;
	public final Integer explosionCount;
	public final Integer sourceEntityId;
	public final Integer sourceEntityIdMin;
	public final Integer sourceEntityIdMax;
	public final Integer emOrder;
	public final Integer emOrderEnd;
	public final Integer emWave;
	public final double[] pos;
	public final double[] vel;
	public final double[] requested;
	public final double[] actual;
	public final double[] dv;
	public final double[] singleDv;
	public final Integer fuse;
	public final Boolean hitX;
	public final Boolean hitY;
	public final Boolean hitZ;
	public final Boolean onGround;
	public final Double radius;
	public final Double dist;
	public final Double exposure;
	public final String reason;

	private TraceEvent(Builder b) {
		this.seq = b.seq;
		this.tick = b.tick;
		this.type = b.type;
		this.count = b.count;
		this.entityId = b.entityId;
		this.entityIdMin = b.entityIdMin;
		this.entityIdMax = b.entityIdMax;
		this.uuid = b.uuid;
		this.explosionId = b.explosionId;
		this.explosionCount = b.explosionCount;
		this.sourceEntityId = b.sourceEntityId;
		this.sourceEntityIdMin = b.sourceEntityIdMin;
		this.sourceEntityIdMax = b.sourceEntityIdMax;
		this.emOrder = b.emOrder;
		this.emOrderEnd = b.emOrderEnd;
		this.emWave = b.emWave;
		this.pos = b.pos;
		this.vel = b.vel;
		this.requested = b.requested;
		this.actual = b.actual;
		this.dv = b.dv;
		this.singleDv = b.singleDv;
		this.fuse = b.fuse;
		this.hitX = b.hitX;
		this.hitY = b.hitY;
		this.hitZ = b.hitZ;
		this.onGround = b.onGround;
		this.radius = b.radius;
		this.dist = b.dist;
		this.exposure = b.exposure;
		this.reason = b.reason;
	}

	public static Builder builder(long seq, long tick, String type) {
		return new Builder(seq, tick, type);
	}

	public static final class Builder {
		private final long seq;
		private final long tick;
		private final String type;
		private Integer count;
		private Integer entityId;
		private Integer entityIdMin;
		private Integer entityIdMax;
		private String uuid;
		private Integer explosionId;
		private Integer explosionCount;
		private Integer sourceEntityId;
		private Integer sourceEntityIdMin;
		private Integer sourceEntityIdMax;
		private Integer emOrder;
		private Integer emOrderEnd;
		private Integer emWave;
		private double[] pos;
		private double[] vel;
		private double[] requested;
		private double[] actual;
		private double[] dv;
		private double[] singleDv;
		private Integer fuse;
		private Boolean hitX;
		private Boolean hitY;
		private Boolean hitZ;
		private Boolean onGround;
		private Double radius;
		private Double dist;
		private Double exposure;
		private String reason;

		private Builder(long seq, long tick, String type) {
			this.seq = seq;
			this.tick = tick;
			this.type = type;
		}

		public Builder count(int count) { this.count = count; return this; }
		public Builder entityId(int id) { this.entityId = id; return this; }
		public Builder entityIdRange(int min, int max) { this.entityIdMin = min; this.entityIdMax = max; return this; }
		public Builder uuid(String uuid) { this.uuid = uuid; return this; }
		public Builder explosionId(int id) { this.explosionId = id; return this; }
		public Builder explosionCount(int count) { this.explosionCount = count; return this; }
		public Builder sourceEntityId(Integer id) { this.sourceEntityId = id; return this; }
		public Builder sourceEntityIdRange(int min, int max) { this.sourceEntityIdMin = min; this.sourceEntityIdMax = max; return this; }
		public Builder emOrder(int order) { this.emOrder = order; return this; }
		public Builder emOrderRange(int start, int end) { this.emOrder = start; this.emOrderEnd = end; return this; }
		public Builder emWave(int wave) { this.emWave = wave; return this; }
		public Builder pos(double x, double y, double z) { this.pos = new double[]{x, y, z}; return this; }
		public Builder vel(double vx, double vy, double vz) { this.vel = new double[]{vx, vy, vz}; return this; }
		public Builder requested(double x, double y, double z) { this.requested = new double[]{x, y, z}; return this; }
		public Builder actual(double x, double y, double z) { this.actual = new double[]{x, y, z}; return this; }
		public Builder dv(double x, double y, double z) { this.dv = new double[]{x, y, z}; return this; }
		public Builder singleDv(double x, double y, double z) { this.singleDv = new double[]{x, y, z}; return this; }
		public Builder fuse(int fuse) { this.fuse = fuse; return this; }
		public Builder hits(boolean hitX, boolean hitY, boolean hitZ, boolean onGround) {
			this.hitX = hitX;
			this.hitY = hitY;
			this.hitZ = hitZ;
			this.onGround = onGround;
			return this;
		}
		public Builder radius(double radius) { this.radius = radius; return this; }
		public Builder dist(double dist) { this.dist = dist; return this; }
		public Builder exposure(double exposure) { this.exposure = exposure; return this; }
		public Builder reason(String reason) { this.reason = reason; return this; }

		public TraceEvent build() {
			return new TraceEvent(this);
		}
	}
}
