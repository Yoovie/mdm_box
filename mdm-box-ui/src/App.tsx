import { BrowserRouter, Navigate, Route, Routes } from 'react-router-dom'
import { Layout } from '@/components/Layout'
import { MetamodelPage } from '@/pages/MetamodelPage'
import { RecordsPage } from '@/pages/RecordsPage'
import { RequestsPage } from '@/pages/RequestsPage'
import { ImportPage } from '@/pages/ImportPage'
import { OutboxPage } from '@/pages/OutboxPage'
import { ExportPage } from '@/pages/ExportPage'
import { ChecksPage } from '@/pages/ChecksPage'
import { TypesPage } from '@/pages/TypesPage'
import { StewardPage } from '@/pages/StewardPage'

export default function App() {
  return <BrowserRouter><Routes><Route element={<Layout />}>
    <Route index element={<Navigate to="/metamodel" replace />} />
    <Route path="/metamodel" element={<MetamodelPage />} />
    <Route path="/records" element={<RecordsPage />} />
    <Route path="/requests" element={<RequestsPage />} />
    <Route path="/create-request" element={<Navigate to="/requests" replace />} />
    <Route path="/import" element={<ImportPage />} />
    <Route path="/export" element={<ExportPage />} />
    <Route path="/outbox" element={<OutboxPage />} />
    <Route path="/checks" element={<ChecksPage />} />
    <Route path="/steward" element={<StewardPage />} />
    <Route path="/types" element={<TypesPage />} />
    <Route path="*" element={<Navigate to="/metamodel" replace />} />
  </Route></Routes></BrowserRouter>
}
