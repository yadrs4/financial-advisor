export function CategoryBadge({
  category,
  status,
}: {
  category: string;
  status: 'PENDING' | 'COMPLETED';
}) {
  if (status === 'PENDING') {
    return (
      <span className="badge badge-pending">
        <span className="spinner" /> Categorizing...
      </span>
    );
  }
  return <span className="badge badge-category">{category}</span>;
}