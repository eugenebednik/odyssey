/// <reference types="google.maps" />

// Nocturne dark style for the live map: land sits on the canvas colour, roads a step lighter,
// labels muted, water a deep indigo — so the tiles and the glass/atmosphere overlays read as one
// surface. (JSON styles apply when no cloud map id is set; with NUXT_PUBLIC_GOOGLE_MAPS_MAP_ID
// the styling comes from that cloud style instead.)
export const NOCTURNE_MAP_STYLE: google.maps.MapTypeStyle[] = [
  { elementType: 'geometry', stylers: [{ color: '#12141f' }] },
  { elementType: 'labels.text.fill', stylers: [{ color: '#75798c' }] },
  { elementType: 'labels.text.stroke', stylers: [{ color: '#12141f' }, { weight: 3 }] },
  { elementType: 'labels.icon', stylers: [{ visibility: 'off' }] },
  { featureType: 'administrative', elementType: 'geometry.stroke', stylers: [{ color: '#3f424d' }] },
  { featureType: 'administrative.locality', elementType: 'labels.text.fill', stylers: [{ color: '#b2b6ca' }] },
  { featureType: 'administrative.neighborhood', elementType: 'labels.text.fill', stylers: [{ color: '#9397ab' }] },
  { featureType: 'landscape.man_made', elementType: 'geometry', stylers: [{ color: '#151726' }] },
  { featureType: 'landscape.natural', elementType: 'geometry', stylers: [{ color: '#121520' }] },
  { featureType: 'poi', elementType: 'geometry', stylers: [{ color: '#171a29' }] },
  { featureType: 'poi', elementType: 'labels.text.fill', stylers: [{ color: '#75798c' }] },
  { featureType: 'poi.business', stylers: [{ visibility: 'off' }] },
  { featureType: 'poi.park', elementType: 'geometry', stylers: [{ color: '#131b26' }] },
  { featureType: 'road', elementType: 'geometry', stylers: [{ color: '#232532' }] },
  { featureType: 'road', elementType: 'geometry.stroke', stylers: [{ color: '#171926' }] },
  { featureType: 'road', elementType: 'labels.text.fill', stylers: [{ color: '#9397ab' }] },
  { featureType: 'road.local', elementType: 'geometry', stylers: [{ color: '#1e2030' }] },
  { featureType: 'road.arterial', elementType: 'geometry', stylers: [{ color: '#292b3a' }] },
  { featureType: 'road.highway', elementType: 'geometry', stylers: [{ color: '#303348' }] },
  { featureType: 'road.highway', elementType: 'geometry.stroke', stylers: [{ color: '#1a1c2a' }] },
  { featureType: 'transit', elementType: 'geometry', stylers: [{ color: '#1c1e2e' }] },
  { featureType: 'transit.station', elementType: 'labels.text.fill', stylers: [{ color: '#75798c' }] },
  { featureType: 'water', elementType: 'geometry', stylers: [{ color: '#15183a' }] },
  { featureType: 'water', elementType: 'labels.text.fill', stylers: [{ color: '#4c5397' }] },
]
