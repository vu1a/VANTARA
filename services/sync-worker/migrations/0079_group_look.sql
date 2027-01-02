-- بانر المجموعة، ومن يغيّر اسمها وصورتها وبانرها (المالك، 2 يناير 2027). توسعة فقط: لا صف قائم يُعاد كتابته.
--
-- banner_key: صورة اختاروها. NULL = آخر عمل شاركوه، كما كان.
-- edit_by: 'all' كل عضو فيها، 'owner' مالكها وحده. المالك وحده يبدّل هذا الضبط.
ALTER TABLE conversations ADD COLUMN banner_key TEXT;
ALTER TABLE conversations ADD COLUMN edit_by TEXT NOT NULL DEFAULT 'all';
ALTER TABLE majlis_meta ADD COLUMN banner_key TEXT;
ALTER TABLE majlis_meta ADD COLUMN edit_by TEXT NOT NULL DEFAULT 'all';
