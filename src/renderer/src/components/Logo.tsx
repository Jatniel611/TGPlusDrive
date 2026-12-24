export function Logo({ className = '' }: { className?: string }): JSX.Element {
  return (
    <img
      src="./logo.png"
      alt="TGPlusDrive"
      draggable={false}
      className={`select-none object-contain ${className}`}
    />
  )
}
